package app.wheelremote;

import android.service.notification.NotificationListenerService;

/**
 * Android only lets an app read and control other apps' media sessions
 * (MediaSessionManager.getActiveSessions) if the user has granted it "Notification access",
 * and that permission is granted to a NotificationListenerService. We never look at
 * notifications themselves.
 *
 * Android keeps this service running while access is on, which also lets us watch the
 * music app in the background (to keep shuffle on across playlists).
 */
public class MediaListener extends NotificationListenerService {

    @Override
    public void onListenerConnected() {
        Core.get(this).hub.start();
    }
}
