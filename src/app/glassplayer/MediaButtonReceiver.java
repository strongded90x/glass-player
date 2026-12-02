package app.glassplayer;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import android.view.KeyEvent;

/** Headset / Bluetooth buttons when our session is not alive (e.g. after the process was killed). */
public class MediaButtonReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent intent) {
        if (!Intent.ACTION_MEDIA_BUTTON.equals(intent.getAction())) return;
        KeyEvent ke = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent.class);
        if (ke == null || ke.getAction() != KeyEvent.ACTION_DOWN) return;
        Intent s = new Intent(c, PlaybackService.class).setAction(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, ke);
        try { c.startForegroundService(s); } catch (Exception e) { Log.w("GlassButtons", "cannot start service: " + e); }
    }
}
