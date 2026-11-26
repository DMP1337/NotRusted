package com.radolyn.ayugram.ui;

import android.content.Context;

import com.radolyn.ayugram.utils.AyuGhostPreferences;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBarMenuSubItem;
import org.telegram.ui.ActionBar.ActionBarPopupWindow;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.PopupSwipeBackLayout;

public class GhostModeExclusionPopupWrapper {

    public final ActionBarPopupWindow.ActionBarPopupWindowLayout windowLayout;
    private final long dialogId;
    private final ActionBarMenuSubItem readItem;
    private final ActionBarMenuSubItem typingItem;

    public GhostModeExclusionPopupWrapper(Context context, PopupSwipeBackLayout swipeBackLayout, long dialogId, Theme.ResourcesProvider resourcesProvider) {
        this.dialogId = dialogId;
        windowLayout = new ActionBarPopupWindow.ActionBarPopupWindowLayout(context, R.drawable.popup_fixed_alert4, resourcesProvider);
        windowLayout.setFitItems(true);

        if (swipeBackLayout != null) {
            ActionBarMenuSubItem backItem = new ActionBarMenuSubItem(context, true, false, resourcesProvider);
            backItem.setTextAndIcon(LocaleController.getString(R.string.Back), R.drawable.msg_arrow_back);
            backItem.setOnClickListener(v -> swipeBackLayout.closeForeground());
            windowLayout.addView(backItem);
            windowLayout.addView(new ActionBarPopupWindow.GapView(context, resourcesProvider));
        }

        readItem = new ActionBarMenuSubItem(context, true, false, false, resourcesProvider);
        readItem.setTextAndIcon(LocaleController.getString(R.string.GhostExcludeRead), R.drawable.msg_markread);
        readItem.setOnClickListener(v -> {
            boolean next = !AyuGhostPreferences.getGhostModeReadExclusion(this.dialogId);
            AyuGhostPreferences.setGhostModeReadExclusion(this.dialogId, next);
            updateItems();
        });
        windowLayout.addView(readItem);

        typingItem = new ActionBarMenuSubItem(context, true, false, true, resourcesProvider);
        typingItem.setTextAndIcon(LocaleController.getString(R.string.GhostExcludeTyping), R.drawable.msg_edit);
        typingItem.setOnClickListener(v -> {
            boolean next = !AyuGhostPreferences.getGhostModeTypingExclusion(this.dialogId);
            AyuGhostPreferences.setGhostModeTypingExclusion(this.dialogId, next);
            updateItems();
        });
        windowLayout.addView(typingItem);

        updateItems();
    }

    public void updateItems() {
        readItem.setChecked(AyuGhostPreferences.getGhostModeReadExclusion(dialogId));
        typingItem.setChecked(AyuGhostPreferences.getGhostModeTypingExclusion(dialogId));
    }
}
