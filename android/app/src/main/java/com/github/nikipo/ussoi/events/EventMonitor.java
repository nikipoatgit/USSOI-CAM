package com.github.nikipo.ussoi.events;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.usb.UsbManager;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.Settings.Global;

import androidx.core.content.ContextCompat;

import com.github.nikipo.ussoi.control.RequestRouter;
import com.github.nikipo.ussoi.logging.AppLog;
import com.github.nikipo.ussoi.storage.Settings;

import java.util.function.Consumer;
import java.util.function.Supplier;

import ussoi.v1.AlarmState;
import ussoi.v1.DeviceEvent;
import ussoi.v1.Error;
import ussoi.v1.ErrorCode;
import ussoi.v1.EventRule;
import ussoi.v1.EventRules;
import ussoi.v1.EventSupport;
import ussoi.v1.EventTrigger;
import ussoi.v1.Ok;
import ussoi.v1.Request;
import ussoi.v1.Response;
import ussoi.v1.Telemetry;

/**
 * Watches the phone by its rules, also while it is offline, reports what happens and gives the alarm. Each
 * {@code Session} makes one. All methods are called on the control thread, and all callbacks arrive on it.
 */
public final class EventMonitor implements RequestRouter.EventHandler {

    /** What the monitor tells. */
    public interface Listener {
        /** The rules or the alarm changed; see {@link #rules} and {@link #alarm}. */
        void onEventsChanged();

        /** A rule fired, or the alarm has a problem. */
        void onEvent(DeviceEvent event);
    }

    /** Nothing of this changes fast. */
    private static final long READ_MS = 5_000;
    private static final long RULE_ALARM_MS = 60_000;
    private static final long MAX_ALARM_MS = 10 * 60_000;

    private final Context context;
    private final Settings settings;
    private final Handler handler;
    private final Supplier<Telemetry> reader;
    private final Listener listener;
    private final SensorManager sensors;
    private final Sensor accelerometer;
    private final SosAlarm sos;
    private final EventSupport support;
    private final EventRuleBook book;
    private final EventEvaluator evaluator;
    private final Runnable readAgain = this::read;
    private AlarmState alarm = AlarmState.getDefaultInstance();
    private boolean running;
    /** Not {@code null} while the accelerometer is on, which is only while a rule needs it. */
    private SensorEventListener motion;

    /**
     * @param control the looper of the control thread
     * @param reader  gives battery, network and location at this moment
     */
    public EventMonitor(Context context, Settings settings, Looper control, Supplier<Telemetry> reader, Listener listener) {
        this.context = context;
        this.settings = settings;
        this.reader = reader;
        this.listener = listener;
        handler = new Handler(control);
        sensors = context.getSystemService(SensorManager.class);
        accelerometer = sensors == null ? null : sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        sos = new SosAlarm(context, state -> handler.post(() -> alarmChanged(state)),
                () -> handler.post(() -> report(null, false, "The light cannot blink while a camera is in use.")));
        support = findSupport();
        book = new EventRuleBook(settings.eventRules(), support, settings::setEventRules);
        evaluator = new EventEvaluator(book.all().getRulesList(), this::fired);
    }

    private EventSupport findSupport() {
        EventSupport.Builder result = EventSupport.newBuilder().setAlarmSound(true).setAreaCorners(true).setAlarmLight(sos.hasLight());
        for (EventTrigger trigger : EventTrigger.values()) {
            if (trigger == EventTrigger.UNRECOGNIZED || trigger == EventTrigger.EVENT_TRIGGER_UNSPECIFIED) continue;
            if (trigger == EventTrigger.EVENT_TRIGGER_MOVED && accelerometer == null) continue;
            result.addTriggers(trigger);
        }
        return result.build();
    }

    /** What this phone can watch and do, for its greeting. */
    public EventSupport support() {
        return support;
    }

    public EventRules rules() {
        return book.all();
    }

    public AlarmState alarm() {
        return alarm;
    }

    /** Starts to watch. Call it once. */
    public void start() {
        running = true;
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_POWER_CONNECTED);
        filter.addAction(Intent.ACTION_POWER_DISCONNECTED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        ContextCompat.registerReceiver(context, broadcasts, filter, null, handler, ContextCompat.RECEIVER_NOT_EXPORTED);
        noticeRestart();
        followMotion();
        read();
    }

    /** Ends everything, also an alarm. */
    public void stop() {
        if (running) context.unregisterReceiver(broadcasts);
        running = false;
        handler.removeCallbacks(readAgain);
        followMotion();
        sos.release();
    }

    @Override
    public void handle(Request request, Consumer<Response> reply) {
        Error problem = null;
        switch (request.getCommandCase()) {
            case SAVE_EVENT_RULE:
                problem = book.save(request.getSaveEventRule().getRule());
                break;
            case REMOVE_EVENT_RULE:
                problem = book.remove(request.getRemoveEventRule().getRuleId());
                break;
            default:
                boolean light = request.getSetAlarm().getLight();
                if (light && !support.getAlarmLight()) {
                    problem = Error.newBuilder().setCode(ErrorCode.ERROR_CODE_UNSUPPORTED).setMessage("This phone has no light.").build();
                } else {
                    sos.set(request.getSetAlarm().getSound(), light, MAX_ALARM_MS);
                }
        }
        reply.accept(problem == null ? Response.newBuilder().setOk(Ok.getDefaultInstance()).build()
                : Response.newBuilder().setError(problem).build());
        if (problem != null || request.hasSetAlarm()) return;
        evaluator.setRules(book.all().getRulesList());
        followMotion();
        listener.onEventsChanged();
    }

    private void alarmChanged(AlarmState state) {
        alarm = state;
        if (running) listener.onEventsChanged();
    }

    private void fired(EventRule rule, String message) {
        report(rule.getTrigger(), rule.getAlertSound(), message);
        if (rule.getAlarmSound() || rule.getAlarmLight()) sos.add(rule.getAlarmSound(), rule.getAlarmLight(), RULE_ALARM_MS);
    }

    /** @param trigger {@code null} if it is only a problem for the operator to read */
    private void report(EventTrigger trigger, boolean withSound, String message) {
        if (!running) return;
        DeviceEvent.Builder event = DeviceEvent.newBuilder().setTimestampMs(System.currentTimeMillis())
                .setLevel(DeviceEvent.Level.LEVEL_WARN).setComponent("events").setMessage(message).setAlertSound(withSound);
        if (trigger != null) event.setTrigger(trigger);
        listener.onEvent(event.build());
    }

    private void read() {
        evaluator.read(reader.get(), freeGb());
        handler.postDelayed(readAgain, READ_MS);
    }

    /** Free space of the storage for recordings and apps, in GB. Below 0 if Android does not say. */
    private static double freeGb() {
        try {
            return new StatFs(Environment.getDataDirectory().getPath()).getAvailableBytes() / 1e9;
        } catch (IllegalArgumentException e) {
            return -1;
        }
    }

    /** Compares how often Android has started with the last time. The very first time there is nothing to compare. */
    private void noticeRestart() {
        int boots = Global.getInt(context.getContentResolver(), Global.BOOT_COUNT, -1);
        int before = settings.bootCount();
        if (boots < 0 || boots == before) return;
        settings.setBootCount(boots);
        if (before >= 0) evaluator.happened(EventTrigger.EVENT_TRIGGER_PHONE_RESTARTED, "The phone was restarted.");
    }

    /** Switches the accelerometer on or off, as the rules need it. */
    private void followMotion() {
        boolean wanted = running && accelerometer != null && evaluator.watches(EventTrigger.EVENT_TRIGGER_MOVED);
        if (wanted == (motion != null)) return;
        if (!wanted) {
            sensors.unregisterListener(motion);
            motion = null;
            return;
        }
        MotionDetector detector = new MotionDetector();
        motion = new SensorEventListener() {
            @Override
            public void onSensorChanged(SensorEvent event) {
                if (motion == this && detector.add(SystemClock.elapsedRealtime(), event.values[0], event.values[1], event.values[2])) {
                    evaluator.happened(EventTrigger.EVENT_TRIGGER_MOVED, "The phone was moved.");
                }
            }

            @Override
            public void onAccuracyChanged(Sensor sensor, int accuracy) {
            }
        };
        if (!sensors.registerListener(motion, accelerometer, SensorManager.SENSOR_DELAY_NORMAL, handler)) {
            AppLog.w("events", "The accelerometer does not start");
        }
    }

    private final BroadcastReceiver broadcasts = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent intent) {
            if (!running || intent.getAction() == null) return;
            switch (intent.getAction()) {
                case Intent.ACTION_SCREEN_ON:
                    evaluator.happened(EventTrigger.EVENT_TRIGGER_SCREEN_ON, "The screen was turned on.");
                    break;
                case Intent.ACTION_POWER_CONNECTED:
                    evaluator.happened(EventTrigger.EVENT_TRIGGER_CHARGER_PLUGGED_IN, "The charger was plugged in.");
                    break;
                case Intent.ACTION_POWER_DISCONNECTED:
                    evaluator.happened(EventTrigger.EVENT_TRIGGER_CHARGER_UNPLUGGED, "The charger was unplugged.");
                    break;
                case UsbManager.ACTION_USB_DEVICE_DETACHED:
                    evaluator.happened(EventTrigger.EVENT_TRIGGER_USB_UNPLUGGED, "A USB device was unplugged.");
                    break;
                default:
            }
        }
    };
}
