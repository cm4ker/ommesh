package dev.cm4ker.meshnet;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

/**
 * Keeps the app running while it is linked to a radio ({@link MeshRelay}), with the app in the
 * background or swiped away: a foreground service of the connected-device kind, with the notice
 * Android requires for one. Without it Android may stop or freeze the app soon after it leaves
 * the screen, and the radio's messages would wait unread. It holds nothing itself; the link
 * lives in the process.
 *
 * <p>While a coverage survey runs it is of the location kind as well: Android hands the phone's
 * position to an app out of sight only through such a service, and only one started while the
 * app was on screen, as a survey is. Its notice then says how the survey goes, since it is what a
 * locked phone shows of it: how long, how many points, and who heard the last one.
 */
public class MeshRelayService extends Service {
    private static final String TAG = "MeshRelay";
    private static final String CHANNEL = "link";
    /**
     * The notice's channel while a survey runs. The link's own is a quiet one, which Android keeps
     * under every other notice and a phone may leave off the locked screen; a survey's notice is
     * what the reader glances at there, so it goes with the ones that show, though it makes no sound.
     */
    private static final String SURVEY_CHANNEL = "survey";
    /** The channel of the notice from when it only showed while the radio was shared. */
    private static final String OLD_CHANNEL = "relay";
    private static final int NOTICE_ID = 0x4d52;
    private static final NoticeState link = new NoticeState();

    /** A coverage survey running, as its notice says it: the radio core's title and line, and when it began (ms). */
    static final class Survey {
        final String title;
        final String text;
        final long since;
        final int points;

        Survey(String title, String text, long since, int points) {
            this.title = title;
            this.text = text;
            this.since = since;
            this.points = points;
        }
    }

    /** What the notice says: which radio, and how it is. */
    static final class State {
        final String name;
        final boolean up;
        final boolean sharing;
        final boolean computer;
        /** The coverage survey running; null when none is. */
        final Survey survey;

        State(String name, boolean up, boolean sharing, boolean computer, Survey survey) {
            this.name = name;
            this.up = up;
            this.sharing = sharing;
            this.computer = computer;
            this.survey = survey;
        }
    }

    // The relay and this non-sticky service run on the same main looper. Keep
    // the latest line while Android starts the service. A regular notify()
    // before startForeground succeeds would create a separate, stale notice.
    static final class NoticeState {
        private State latest;
        private boolean foreground;

        void requested(State state) {
            latest = state;
        }

        State current() {
            return latest;
        }

        boolean update(State state) {
            if (latest == null) return false;
            latest = state;
            return foreground;
        }

        void promoted() {
            foreground = true;
        }

        void destroyed() {
            // A new start may already be queued behind the service being destroyed.
            foreground = false;
        }

        void stop() {
            foreground = false;
            latest = null;
        }
    }

    static void start(Context context, State state) {
        try {
            ContextCompat.startForegroundService(context, new Intent(context, MeshRelayService.class));
            link.requested(state);
        } catch (RuntimeException e) {
            // Refused from the background (Android 12 and later): the link still works while the app is open.
            // If the service is already promoted in the foreground, still refresh its notification.
            Log.w(TAG, "the background service did not start", e);
            update(context, state);
        }
    }

    /** A new line in the notice, when the radio or a computer comes or goes. */
    static void update(Context context, State state) {
        if (!link.update(state)) return;
        NotificationManager notices = context.getSystemService(NotificationManager.class);
        if (notices != null && notices.areNotificationsEnabled()) notices.notify(NOTICE_ID, notice(context, state));
    }

    static void stop(Context context) {
        link.stop();
        context.stopService(new Intent(context, MeshRelayService.class));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        State state = link.current();
        if (state == null) {
            // The link closed before the command arrived or its process died.
            // Fulfill Android's startForegroundService() contract before stopping so API 26+ never crashes.
            Notification fallback = notice(this, new State(null, false, false, false, null));
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTICE_ID, fallback, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
                } else {
                    startForeground(NOTICE_ID, fallback);
                }
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
            } catch (RuntimeException e) {
                Log.w(TAG, "the stopping background service could not enter foreground", e);
            }
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        Notification notice = notice(this, state);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                if (state.survey == null || !locating(notice)) startForeground(NOTICE_ID, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTICE_ID, notice);
            }
            link.promoted();
        } catch (RuntimeException e) {
            Log.w(TAG, "the background service was refused", e);
            link.stop();
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        // Not restarted by Android after the process dies: the link went with it.
        return START_NOT_STICKY;
    }

    /**
     * Takes the location kind beside the connected-device one, for a survey. Android refuses it
     * without leave to read the position, or when the service was not started from the screen;
     * the survey then only runs while the app is open, and the link stays as it was.
     */
    private boolean locating(Notification notice) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false;
        try {
            startForeground(NOTICE_ID, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE | ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "the background service may not read the phone's position", e);
            return false;
        }
    }

    @Override
    public void onDestroy() {
        link.destroyed();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private static Notification notice(Context context, State state) {
        NotificationManager notices = context.getSystemService(NotificationManager.class);
        if (notices != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && notices.getNotificationChannel(CHANNEL) == null) {
            notices.deleteNotificationChannel(OLD_CHANNEL);
        }
        // Made again each time: the same id keeps the reader's settings, and takes the name in the language now.
        if (notices != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, Words.get(context, "relayChannel", "Radio connection"), NotificationManager.IMPORTANCE_LOW);
            channel.setDescription(Words.get(context, "relayChannelHint", "Shown while the app keeps the radio connected in the background."));
            channel.setShowBadge(false);
            notices.createNotificationChannel(channel);
            NotificationChannel survey = new NotificationChannel(SURVEY_CHANNEL, Words.get(context, "channelSurvey", "Coverage survey"), NotificationManager.IMPORTANCE_DEFAULT);
            survey.setDescription(Words.get(context, "channelSurveyHint", "Shown while a coverage survey runs: its time, its points and who heard the last one."));
            survey.setShowBadge(false);
            survey.setSound(null, null);
            survey.enableVibration(false);
            // Nothing in it is private: a point count and a repeater's name.
            survey.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            notices.createNotificationChannel(survey);
        }
        String name = state.name == null || state.name.isEmpty() ? Words.get(context, "relayTheRadio", "the radio") : state.name;
        String title;
        String text;
        if (state.survey != null) {
            // The survey is what the reader looks at the locked phone for; its own line says when the radio is away.
            boolean said = state.survey.title != null && !state.survey.title.isEmpty();
            title = said ? state.survey.title : Words.get(context, "relaySurvey", "Coverage survey running");
            text = state.survey.text == null ? "" : state.survey.text;
        } else if (!state.up) {
            title = Words.get(context, "relayReconnecting", "Reconnecting to {name}", name);
            text = Words.get(context, "relayWaitingRadio", "Waiting for the radio");
        } else if (state.sharing) {
            title = Words.get(context, "relaySharing", "Sharing {name}", name);
            text = state.computer ? Words.get(context, "relayComputer", "A computer is connected") : Words.get(context, "relayWaitingComputer", "Waiting for a computer");
        } else {
            title = Words.get(context, "relayConnected", "Connected to {name}", name);
            text = Words.get(context, "relayAppClosed", "Messages arrive with the app closed");
        }
        boolean timed = state.survey != null && state.survey.since > 0;
        Intent open = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        PendingIntent tap = open == null ? null : PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new NotificationCompat.Builder(context, state.survey != null ? SURVEY_CHANNEL : CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_meshnet)
            .setVisibility(state.survey != null ? NotificationCompat.VISIBILITY_PUBLIC : NotificationCompat.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            // A group of its own: left to Android, it is folded into one card with the chats' notices, a line each.
            .setGroup(state.survey != null ? SURVEY_CHANNEL : null)
            // Android 16 shows such a notice apart from the rest, on the locked screen too, with the count in the status bar.
            .setRequestPromotedOngoing(state.survey != null)
            .setShortCriticalText(state.survey != null && state.survey.points > 0 ? String.valueOf(state.survey.points) : null)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(tap)
            .setOngoing(true)
            .setSilent(true)
            // A survey's notice counts its time up by itself, which costs the app nothing.
            .setShowWhen(timed)
            .setUsesChronometer(timed)
            .setWhen(timed ? state.survey.since : 0)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build();
    }
}
