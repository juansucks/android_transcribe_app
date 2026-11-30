package dev.notune.transcribe;

import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

/**
 * Starts live subtitles in one tap. It has no screen of its own (the manifest
 * gives it a transparent theme): it runs the permission flow (overlay
 * permission, then screen-capture consent) and hands the result to
 * {@link LiveSubtitleService}.
 *
 * <p>The subtitle language is no longer chosen here; it is part of
 * Speech models -> Language ({@link ModelsActivity}).
 */
public class LiveSubtitleActivity extends AppCompatActivity {
    private static final String TAG = "LiveSubtitleActivity";
    private MediaProjectionManager mProjectionManager;
    private boolean mWaitingForOverlayPermission = false;
    private boolean mProjectionStarted = false;

    private final ActivityResultLauncher<Intent> projectionLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() != RESULT_OK || result.getData() == null) {
                    Toast.makeText(this, getString(R.string.subs_capture_denied), Toast.LENGTH_SHORT).show();
                    finish();
                    return;
                }

                Intent serviceIntent = new Intent(this, LiveSubtitleService.class);
                serviceIntent.setAction(LiveSubtitleService.ACTION_START);
                serviceIntent.putExtra("code", result.getResultCode());
                serviceIntent.putExtra("data", result.getData());

                startForegroundService(serviceIntent);
                finish();
            });

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        mProjectionManager = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);

        if (Settings.canDrawOverlays(this)) {
            startProjection();
            return;
        }
        // Defer launching Settings until the activity has entered its
        // foreground, so onResume does not mistake the initial launch
        // for a return from the permission screen.
        getWindow().getDecorView().post(() -> {
            if (isFinishing()) {
                return;
            }
            if (Settings.canDrawOverlays(this)) {
                startProjection();
            } else {
                mWaitingForOverlayPermission = true;
                openOverlaySettings();
            }
        });
    }

    private void openOverlaySettings() {
        Toast.makeText(this, getString(R.string.subs_grant_overlay), Toast.LENGTH_LONG).show();

        try {
            // Use the specific app overlay settings page
            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            Log.e(TAG, "Failed to open overlay settings", e);
            // Fallback: open app settings
            try {
                Intent appSettings = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName()));
                appSettings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(appSettings);
                Toast.makeText(this, getString(R.string.subs_grant_overlay), Toast.LENGTH_LONG).show();
            } catch (Exception e2) {
                Log.e(TAG, "Failed to open app settings", e2);
                Toast.makeText(this, getString(R.string.subs_overlay_required), Toast.LENGTH_SHORT).show();
                finish();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();

        // Back from the overlay permission screen: carry on if it was granted.
        if (mWaitingForOverlayPermission) {
            mWaitingForOverlayPermission = false;
            if (Settings.canDrawOverlays(this)) {
                startProjection();
            } else {
                Toast.makeText(this, getString(R.string.subs_overlay_required), Toast.LENGTH_SHORT).show();
                finish();
            }
        }
    }

    private void startProjection() {
        if (mProjectionStarted) {
            return;
        }
        mProjectionStarted = true;
        projectionLauncher.launch(mProjectionManager.createScreenCaptureIntent());
    }
}
