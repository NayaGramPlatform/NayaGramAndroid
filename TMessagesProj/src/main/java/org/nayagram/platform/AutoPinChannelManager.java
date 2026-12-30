package org.nayagram.platform;


import org.telegram.tlgen.*;
import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.ChatObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;

/**
 * AutoPinChannelManager handles automatic joining and pinning of the official
 * NayaGram channel (https://t.me/NayaGramPro) for every logged-in user or new account,
 * and enforces that the official channel remains permanently pinned at the top of the chat list.
 */
public final class AutoPinChannelManager {

    private static final String PREF_NAME = "nayagram_autopin_prefs";
    private static final String KEY_CHANNEL_PINNED = "channel_pinned_v3_";
    private static final String KEY_OFFICIAL_DIALOG_ID = "official_dialog_id_";
    private static final String KEY_JOINED_SENT = "official_joined_sent_v2_";
    public static final String OFFICIAL_CHANNEL_USERNAME = "NayaGramPro";
    public static final String OFFICIAL_CHANNEL_URL = "https://t.me/NayaGramPro";

    private AutoPinChannelManager() {
    }

    public static void checkAndPinOfficialChannel(int account) {
        checkAndPinChannel(account);
    }

    public static void checkAndPinChannel() {
        checkAndPinChannel(UserConfig.selectedAccount);
    }

    public static void checkAndPinChannel(int account) {
        try {
            if (!UserConfig.getInstance(account).isClientActivated()) {
                return;
            }

            SharedPreferences prefs = ApplicationLoader.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            long userNum = UserConfig.getInstance(account).getClientUserId();

            long savedDialogId = prefs.getLong(KEY_OFFICIAL_DIALOG_ID + userNum, 0);
            boolean joinedSent = prefs.getBoolean(KEY_JOINED_SENT + userNum, false);
            if (savedDialogId != 0) {
                ensureDialogPinned(account, savedDialogId);
                if (joinedSent) {
                    return;
                }
            }

            resolveAndPinChannel(account, OFFICIAL_CHANNEL_USERNAME, (dialogId) -> {
                prefs.edit()
                    .putBoolean(KEY_CHANNEL_PINNED + userNum, true)
                    .putLong(KEY_OFFICIAL_DIALOG_ID + userNum, dialogId)
                    .apply();
                ensureDialogPinned(account, dialogId);
            });
        } catch (Throwable ignored) {
        }
    }

    public interface OnChannelResolvedListener {
        void onResolved(long dialogId);
    }

    private static void resolveAndPinChannel(int account, String username, OnChannelResolvedListener listener) {
        TLMethod_contacts_resolveUsername req = new TLMethod_contacts_resolveUsername();
        req.username = username;

        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> {
            if (error != null || !(response instanceof TLGen_contacts_ResolvedPeer)) {
                return;
            }

            TLGen_contacts_ResolvedPeer resolvedPeer = (TLGen_contacts_ResolvedPeer) response;
            if (resolvedPeer.chats == null || resolvedPeer.chats.isEmpty()) {
                return;
            }

            TLGen_Chat chat = resolvedPeer.chats.get(0);
            if (!ChatObject.isChannel(chat)) {
                return;
            }

            final long dialogId = -chat.id;

            AndroidUtilities.runOnUIThread(() -> {
                try {
                    MessagesController controller = MessagesController.getInstance(account);
                    controller.putChat(chat, false);

                    TLGen_InputChannel_inputChannel input = new TLGen_InputChannel_inputChannel();
                    input.channel_id = chat.id;
                    input.access_hash = chat.access_hash;

                    SharedPreferences prefs = ApplicationLoader.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
                    long userNum = UserConfig.getInstance(account).getClientUserId();
                    boolean joinedSent = prefs.getBoolean(KEY_JOINED_SENT + userNum, false);

                    if (!joinedSent && ChatObject.isNotInChat(chat)) {
                        TLMethod_channels_joinChannel joinReq = new TLMethod_channels_joinChannel();
                        joinReq.channel = input;
                        ConnectionsManager.getInstance(account).sendRequest(joinReq, (joinResp, joinErr) -> {});
                        prefs.edit().putBoolean(KEY_JOINED_SENT + userNum, true).apply();
                    }

                    TLGen_Dialog dialog = controller.dialogs_dict.get(dialogId);
                    if (dialog != null && !dialog.pinned) {
                        controller.pinDialog(dialogId, true, null, 0);
                    }

                    if (listener != null) {
                        listener.onResolved(dialogId);
                    }
                } catch (Throwable ignored) {
                }
            });
        });
    }

    public static void ensureDialogPinned(int account, long dialogId) {
        try {
            MessagesController controller = MessagesController.getInstance(account);
            TLGen_Dialog dialog = controller.dialogs_dict.get(dialogId);
            if (dialog == null || dialog.pinned) {
                return;
            }
            controller.pinDialog(dialogId, true, null, 0);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Returns true if the dialog belongs to the official NayaGramPro channel,
     * which must remain pinned and cannot be unpinned.
     */
    public static boolean isOfficialChannel(long dialogId) {
        return isLockedOfficialChannel(UserConfig.selectedAccount, dialogId);
    }

    public static boolean isLockedOfficialChannel(long dialogId) {
        return isLockedOfficialChannel(UserConfig.selectedAccount, dialogId);
    }

    public static boolean isLockedOfficialChannel(int account, long dialogId) {
        if (dialogId >= 0) {
            return false;
        }
        try {
            long chatId = -dialogId;
            TLGen_Chat chat = MessagesController.getInstance(account).getChat(chatId);
            if (chat != null) {
                if (chat.username != null && OFFICIAL_CHANNEL_USERNAME.equalsIgnoreCase(chat.username)) {
                    return true;
                }
                if (chat.usernames != null) {
                    for (int a = 0; a < chat.usernames.size(); a++) {
                        TLGen_Username u = chat.usernames.get(a);
                        if (u != null && u.active && OFFICIAL_CHANNEL_USERNAME.equalsIgnoreCase(u.username)) {
                            return true;
                        }
                    }
                }
            }

            SharedPreferences prefs = ApplicationLoader.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            long userNum = UserConfig.getInstance(account).getClientUserId();
            long savedDialogId = prefs.getLong(KEY_OFFICIAL_DIALOG_ID + userNum, 0);
            if (savedDialogId != 0 && savedDialogId == dialogId) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
