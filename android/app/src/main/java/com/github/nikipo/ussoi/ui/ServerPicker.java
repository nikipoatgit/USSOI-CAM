package com.github.nikipo.ussoi.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.RadioButton;

import androidx.annotation.NonNull;

import com.github.nikipo.ussoi.R;
import com.github.nikipo.ussoi.databinding.ActivityMainBinding;
import com.github.nikipo.ussoi.databinding.RowServerBinding;
import com.github.nikipo.ussoi.network.DiscoveredServer;
import com.github.nikipo.ussoi.network.ServerAddress;
import com.github.nikipo.ussoi.network.ServerListItem;
import com.github.nikipo.ussoi.storage.Settings;

import java.util.Collections;
import java.util.List;

/**
 * The choice of the ground station: servers found on the network, or a typed address. Choosing never connects.
 * {@link MainActivity} makes it and gives it what the search finds. Every choice is saved in {@link Settings} at once.
 */
final class ServerPicker {

    private final ActivityMainBinding view;
    private final Settings settings;
    private final Context context;
    private List<DiscoveredServer> found = Collections.emptyList();
    /** Whether the address field is open. */
    private boolean typing;

    /** @param typing whether the address field was open before the screen was made again */
    ServerPicker(ActivityMainBinding view, Settings settings, boolean typing) {
        this.view = view;
        this.settings = settings;
        this.context = view.getRoot().getContext();
        this.typing = typing || settings.serverName().isEmpty() && !settings.server().isEmpty();
        view.enterAddress.name.setText(R.string.enter_address);
        view.enterAddress.address.setVisibility(View.GONE);
        view.enterAddress.getRoot().setOnClickListener(v -> openAddress());
        view.server.setContentDescription(context.getString(R.string.enter_address));
        ScreenUtils.bind(view.server, settings.typedServer(), typed -> {
            settings.chooseTypedServer(typed);
            show();
        });
        show();
    }

    /** Whether the address field is open. The screen keeps this over a rotation. */
    boolean isTyping() {
        return typing;
    }

    /**
     * Shows a new result of the search.
     *
     * @param servers all servers seen at this moment, not only the new ones
     */
    void showFound(List<DiscoveredServer> servers) {
        found = servers;
        show();
    }

    /** Opens the address field with the last typed address, and the keyboard. */
    private void openAddress() {
        typing = true;
        settings.chooseTypedServer(settings.typedServer());
        show();
        view.server.requestFocus();
        view.server.setSelection(view.server.length());
        view.server.post(() -> view.server.getContext().getSystemService(
                InputMethodManager.class).showSoftInput(view.server, 0));
    }

    private void choose(ServerListItem row) {
        typing = false;
        settings.chooseDiscoveredServer(row.name, row.url);
        show();
    }

    /** Draws the list, the address field and its note again from the settings. */
    private void show() {
        view.serverError.setVisibility(View.GONE);
        boolean listed = false;
        view.servers.removeAllViews();
        for (ServerListItem row : ServerListItem.of(found, settings.serverName(), settings.server())) {
            listed |= row.chosen;
            addRow(row);
        }
        view.addressBox.setVisibility(typing ? View.VISIBLE : View.GONE);
        mark(view.enterAddress, typing && !listed);
        ScreenUtils.showOrHide(view.addressNote, note(settings.typedServer()));
    }

    private void addRow(ServerListItem row) {
        RowServerBinding line = RowServerBinding.inflate(LayoutInflater.from(context), view.servers, true);
        line.name.setText(row.name);
        line.address.setText(!row.compatible ? context.getString(R.string.not_compatible, row.address)
                : !row.found ? context.getString(R.string.not_found_now, row.address) : row.address);
        mark(line, row.chosen);
        line.getRoot().setEnabled(row.compatible);
        if (row.compatible) line.getRoot().setOnClickListener(v -> choose(row));
        else line.name.setTextColor(context.getColor(R.color.text_secondary));
    }

    /** Shows the check mark, and makes TalkBack read the row as a radio button. */
    private static void mark(RowServerBinding row, boolean chosen) {
        row.check.setVisibility(chosen ? View.VISIBLE : View.INVISIBLE);
        row.getRoot().setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(@NonNull View host, @NonNull AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(RadioButton.class.getName());
                info.setCheckable(true);
                info.setChecked(chosen);
            }
        });
    }

    /** What the user should know about the typed address; empty if there is nothing to say. */
    private String note(String typed) {
        ServerAddress address = ServerAddress.parse(typed);
        if (address == null) return "";
        if (address.isExposed()) return context.getString(R.string.not_encrypted);
        return typed.contains("://") ? "" : context.getString(R.string.server_target, address.toString());
    }
}
