package com.github.nikipo.ussoi.ui;

import android.app.Activity;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.TextView;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.util.function.Consumer;

/** What both screens do in the same way: {@link MainActivity} and {@link SettingsActivity}. */
final class ScreenUtils {

    private ScreenUtils() {
    }

    /** Keeps the content clear of system bars, the camera hole and the keyboard. */
    static void keepClearOfSystemBars(View root) {
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
    }

    /** Keeps the screen from going dark while this activity is visible, or stops doing so. */
    static void keepScreenOn(Activity activity, boolean on) {
        if (on) activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    /** Shows the text, or takes no space if there is none. */
    static void showOrHide(TextView view, CharSequence text) {
        view.setText(text);
        view.setVisibility(text == null || text.length() == 0 ? View.GONE : View.VISIBLE);
    }

    /**
     * Fills the field and reports every change the user makes.
     *
     * @param onEdit gets the whole text after each change
     */
    static void bind(EditText field, String value, Consumer<String> onEdit) {
        field.setText(value);
        field.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable text) {
                onEdit.accept(text.toString());
            }
        });
    }
}
