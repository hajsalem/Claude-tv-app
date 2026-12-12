package app.wheelremote;

import android.service.notification.NotificationListenerService;

/**
 * Empty on purpose. Android only lets an app read and control other apps' media sessions
 * (MediaSessionManager.getActiveSessions) if the user has granted it "Notification access",
 * and that permission is granted to a NotificationListenerService. We never look at
 * notifications themselves.
 */
public class MediaListener extends NotificationListenerService {
}
