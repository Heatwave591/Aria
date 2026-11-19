package com.seamless.home.media

import android.service.notification.NotificationListenerService

/**
 * Intentionally empty. Android only lets an app read other apps' media sessions if it holds
 * "notification access", which is granted to a NotificationListenerService. This class exists so
 * the user can grant that access; NowPlayingMonitor then uses its ComponentName.
 */
class MediaListenerService : NotificationListenerService()
