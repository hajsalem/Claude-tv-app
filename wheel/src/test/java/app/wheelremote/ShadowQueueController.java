package app.wheelremote;

import android.media.session.MediaController;
import android.media.session.MediaSession;

import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowMediaController;

import java.util.List;

/** Robolectric's controller shadow has no queue; this one serves a fixed one for the previews. */
@Implements(MediaController.class)
public class ShadowQueueController extends ShadowMediaController {
    static List<MediaSession.QueueItem> queue;

    @Implementation
    protected List<MediaSession.QueueItem> getQueue() {
        return queue;
    }

    @Implementation
    protected CharSequence getQueueTitle() {
        return queue == null ? null : "Road Trip";
    }
}
