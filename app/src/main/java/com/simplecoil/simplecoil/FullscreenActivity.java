/*
 * Copyright (C) 2018
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.simplecoil.simplecoil;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.drawable.AnimationDrawable;
import android.location.Location;
import android.location.LocationManager;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.media.SoundPool;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.wifi.WifiManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CountDownTimer;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.os.Vibrator;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.util.Log;
import android.util.SparseBooleanArray;
import android.util.SparseIntArray;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.Gravity;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.Animation;
import android.view.animation.AnimationUtils;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.Chronometer;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RelativeLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;

import com.google.zxing.ResultPoint;
import com.journeyapps.barcodescanner.BarcodeCallback;
import com.journeyapps.barcodescanner.BarcodeResult;
import com.journeyapps.barcodescanner.DecoratedBarcodeView;
import com.simplecoil.protocol.GameStartCountdown;
import com.simplecoil.protocol.Powerups;
import com.simplecoil.protocol.RoundStatistics;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * An example full-screen activity that shows and hides the system UI (i.e.
 * status bar and navigation/system bar) with user interaction.
 */
@SuppressWarnings("NonAtomicOperationOnVolatileField")
public class FullscreenActivity extends AppCompatActivity implements PopupMenu.OnMenuItemClickListener {
    private static final String TAG = "scmain";
    private EventKioskController mEventKiosk;
    private AppUpdateController mAppUpdates;
    private String mLastEventLockStatus;
    private boolean mEventWasRestricted;
    private long mLastHostBatteryAt;
    private final com.simplecoil.protocol.GunBatteryHistory mRoundGunBatteries =
            new com.simplecoil.protocol.GunBatteryHistory(20);
    private SharedPreferences mRoundBatteryPreferences;

    private void saveRoundGunBatteries() {
        if (mRoundBatteryPreferences != null)
            mRoundBatteryPreferences.edit().putString("rounds",
                    new org.json.JSONArray(mRoundGunBatteries.snapshot()).toString()).apply();
    }

    private static Object batteryHistoryValue(Object value) throws org.json.JSONException {
        if (value instanceof org.json.JSONArray) {
            java.util.List<Object> list = new java.util.ArrayList<>();
            org.json.JSONArray array = (org.json.JSONArray) value;
            for (int i = 0; i < array.length(); i++) list.add(batteryHistoryValue(array.get(i)));
            return list;
        }
        if (value instanceof org.json.JSONObject) {
            java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
            org.json.JSONObject object = (org.json.JSONObject) value;
            java.util.Iterator<String> keys = object.keys();
            while (keys.hasNext()) { String key = keys.next();map.put(key, batteryHistoryValue(object.get(key))); }
            return map;
        }
        return value;
    }

    private void publishHostBatteryStatus() {
        if (mTcpClient == null || !mTcpClient.hasLobbyConnection()
                || SystemClock.elapsedRealtime() - mLastHostBatteryAt < 5_000) return;
        mLastHostBatteryAt = SystemClock.elapsedRealtime();
        Intent phone = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        int percent = -1;boolean charging = false;
        if (phone != null) {
            int level = phone.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
            int scale = phone.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1);
            int status = phone.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1);
            if (level >= 0 && scale > 0) percent = Math.min(100, (int) (100L * level / scale));
            charging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING
                    || status == android.os.BatteryManager.BATTERY_STATUS_FULL;
        }
        try {
            org.json.JSONArray guns = new org.json.JSONArray();
            GunBattery[] batteries = {mGunBattery, mSecondGunBattery};
            for (int index = 0; index < (isDualGunMode() ? 2 : 1); index++) {
                boolean connected = index == 0 ? mCommunicating : mSecondaryCommunicating;
                GunBattery battery = batteries[index];
                guns.put(new org.json.JSONObject().put("connected", connected).put("type", battery.snapshot().type)
                        .put("id", index == 0 ? mDeviceAddress : mSecondaryDeviceAddress)
                        .put("level", (connected ? battery.level() : GunBattery.Level.UNKNOWN).name().toLowerCase(java.util.Locale.ROOT))
                        .put("voltageTenths", connected ? battery.voltageTenths() : -1)
                        .put("lowPower", connected && gunPowerMode(index == 1).isLowPower()));
            }
            mTcpClient.sendBatteryStatus(new org.json.JSONObject().put("phone", percent).put("charging", charging)
                    .put("guns", guns).put("rounds", new org.json.JSONArray(mRoundGunBatteries.snapshot())));
        } catch (org.json.JSONException failure) { Log.w(TAG, "Unable to prepare host battery status", failure); }
    }

    private boolean eventControlsRestricted() {
        return mEventKiosk != null && mEventKiosk.restricted();
    }

    private void syncEventControls() {
        publishHostBatteryStatus();
        if (mEventKiosk == null) return;
        mEventKiosk.sync();
        String status = mEventKiosk.lockStatus();
        if (mTcpClient != null && !status.equals(mLastEventLockStatus)) {
            mTcpClient.sendEventLockStatus(status);mLastEventLockStatus = status;
        }
        boolean restricted = eventControlsRestricted();
        if (restricted || mEventWasRestricted) {
            for (Button button : new Button[]{mStartGameButton, mEndGameButton, mEndNetworkGameButton, mPlayerSettingsButton})
                if (button != null) button.setEnabled(!restricted);
        }
        mEventWasRestricted = restricted;
    }

    private static final int REQUEST_ENABLE_BT = 1;
    private static final int REQUEST_QR_SCAN = 2;
    private static final int REQUEST_CODE_QR_CAMERA_PERMISSION = 1024;
    private static final int REQUEST_CODE_POWERUP_CAMERA_PERMISSION = 1025;
    private static final float GAME_MODE_TEXT_SIZE_SP = 22f;
    private static final float TEAM_ROSTER_TEXT_SIZE_SP = 13f;
    private static final float PLAYING_SHOTS_TEXT_SIZE_SP = 64f;

    // For testing and debugging network only -- dumps you straight to the play game layout and allows you to switch teams without connecting a blaster
    private static final boolean TEST_NETWORK = false;

    private Button mReconnectButton = null;
    private Button mConnectButton = null;
    private Button mQRConnectButton = null;
    private Button mDedicatedServerButton = null;
    private Button mTeamMinusButton = null;
    private Button mTeamPlusButton = null;
    private Button mTeamQrScanButton = null;
    private Button mPowerupScanButton = null;
    private Button mPowerupSettingsButton = null;
    private Button mSecondGunButton = null;
    private TextView mSecondGunStatusTV = null;
    private View mBossAmmoRow = null;
    private TextView mBossPrimaryShotsTV = null;
    private TextView mBossShotModeTV = null;
    private Button mStartGameButton = null;
    private Button mPlayerSettingsButton = null;
    private Button mEndGameButton = null;
    private Button mEndNetworkGameButton = null;
    private Button mPlayerDataButton = null;
    private ImageView mNetworkStatusIV = null;
    private TextView mNetworkPlayerCountTV = null;
    private TextView mGpsCoordinatesTV = null;
    private TextView mScoreTV = null;
    private TextView mScoreLabelTV = null;
    private TextView mTeamScoreTV = null;
    private TextView mTeamScoreLabelTV = null;
    private TextView mGameModeTV = null;
    private TextView mGameModeLabelTV = null;
    private TextView minfo = null;
    private Button mUseNetworkingButton = null;
    private Button mFiringModeButton = null;
    private TextView mEliminationCountTV = null;
    private TextView mShotsRemainingLabelTV = null;
    private TextView mShotsRemainingTV = null;
    private float mLobbyShotsTextSizePx;
    private RelativeLayout.LayoutParams mLobbyShotsLabelLayoutParams;
    private RelativeLayout.LayoutParams mLobbyShotsLayoutParams;
    private RelativeLayout.LayoutParams mLobbyReloadLayoutParams;
    private RelativeLayout.LayoutParams mLobbyHealthLabelLayoutParams;
    private RelativeLayout.LayoutParams mLobbyRecoilLabelLayoutParams;
    private RelativeLayout.LayoutParams mLobbyRecoilLayoutParams;
    private TextView mRecoilLabelTV = null;
    private TextView mRecoilModeTV = null;
    private TextView mHitsTakenTV = null;
    private TextView mTeamLabelTV = null;
    private TextView mTeamTV = null;
    private TextView mShotModeTV = null;
    private TextView mEliminatedTV = null;
    private TextView mSpawnInTV = null;
    private TextView mEliminatedByTV = null;
    private View mRespawnQrScannerOverlay = null;
    private DecoratedBarcodeView mRespawnQrScanner = null;
    private TextView mRespawnQrScannerPrompt = null;
    private Button mQrScannerCancelButton = null;
    private View mPowerupQrScannerWindow = null;
    private DecoratedBarcodeView mPowerupQrScanner = null;
    private TextView mPowerupQrPrompt = null;
    private boolean mPowerupQrScannerActive;
    private boolean mPowerupQrOpenWhenResumed;
    private final PowerupQrProgress mPowerupQrProgress = new PowerupQrProgress();
    private final DualGunHitDeduper mDualGunHitDeduper = new DualGunHitDeduper();
    private final Random mPowerupRandom = new Random();
    private final Powerups.Authority mSoloPowerupAuthority = new Powerups.Authority();
    private final long[] mPowerupUntil = new long[Powerups.AIRSTRIKE + 1];
    private final Map<Integer, Powerups.Grant> mPowerupDoubleDamage = new HashMap<>();
    private final Map<Integer, String> mPowerupDoubleDamageOwners = new HashMap<>();
    private final Set<Long> mSeenPowerupGrants = new LinkedHashSet<>();
    private final Handler mPowerupHandler = new Handler(Looper.getMainLooper());
    private int mPowerupShieldBonus;
    private int mPowerupSavedShotMode = -1;
    private int mEmpSavedPrimaryAmmo = -1;
    private int mEmpSavedSecondaryAmmo = -1;
    private boolean mPowerupRequestPending;
    private final ArrayDeque<Integer> mPowerupRevealQueue = new ArrayDeque<>();
    private int mPowerupRevealCurrent;
    private PowerupRouletteView mPowerupRoulette;
    private View mPowerupEmpOverlay;
    private TextView mHealthLabelTV = null;
    private TextView mPlayerNameTV = null;
    private ProgressBar mHealthBar = null;
    private ProgressBar mShieldBar = null;
    private ProgressBar mReloadBar = null;
    private ImageView mHitIV = null;
    private View mIncomingHitFlashView = null;
    private ImageView mBatteryLevelIV = null;
    private AnimationDrawable mHitAnimation = null;
    private ImageView mHitPlayerIV = null;
    private AnimationDrawable mHitPlayerAnimation = null;
    private TextView mHitPlayerNameTV = null;
    private TextView mHitConfirmationTV = null;
    private ImageView mShotsFiredIV = null;
    private ImageView mScoreIncreaseIV = null;
    private TextView mScoreIncreasePlayerNameTV = null;
    private final Handler mCombatFeedbackHandler = new Handler(Looper.getMainLooper());
    private Runnable mIncomingHitCleanup;
    private Runnable mHitConfirmationCleanup;
    private Runnable mScoreFeedbackCleanup;
    private TextView mServerIPTV = null;
    private Chronometer mGameTimer = null;
    private Button mGameLimitButton = null;
    private TextView mGameCountDownTV = null;
    private PopupMenu mNetworkPopup = null;

    private FragmentManager mFragmentMgr = null;
    private Fragment mMapFragment = null;

    private CountDownTimer mSpawnTimer = null;
    private CountDownTimer mReloadTimer = null;
    private CountDownTimer mShieldTimer = null;
    private CountDownTimer mHealthTimer = null;
    private CountDownTimer mRespawnShieldBoostTimer = null;
    private CountDownTimer mGameCountdownTimer = null;
    private CountDownTimer mConnectFailTimer = null;
    private CountDownTimer mGameInviteTimer = null;
    private AlertDialog mGameExitDialog;
    private AlertDialog mStopHostingDialog;
    private AlertDialog mLocationSettingsDialog;
    private boolean mLocationSettingsPromptShown;
    private long mGameControlGeneration;
    private boolean mEndVotePrompted;
    private AlertDialog mGameInviteDialog = null;
    private AlertDialog mStartWizardDialog = null;
    private boolean mStartWizardShown;
    private boolean mWizardUsesHub = true;
    private boolean mWizardStartsPhoneHub;
    private boolean mWizardIndoor;
    private boolean mWizardBoss;
    private boolean mUseHubAutoJoin = true;
    private boolean mPhoneHubMode;
    private String mPendingGameInviteID;
    private String mDismissedGameInviteID;
    private long mDismissedGameInviteUntil;
    private boolean mGameTimerRunning = false;
    private static final long GAME_INVITE_AUTO_JOIN_DELAY_MS = 10_000;
    private static final long GAME_INVITE_DECLINE_SUPPRESSION_MS = 30_000;
    // A team checkpoint stays associated with one eliminated player until they
    // either use it, receive a Game Master grant, or complete the wait.
    private int mRespawnQrTeam;
    private boolean mRespawnQrScannerActive;
    private boolean mTeamAssignmentQrScannerActive;
    private boolean mCtfQrScannerActive;
    private boolean mRespawnQrRequestPending;
    private boolean mActivityResumed;
    private boolean mRespawnQrOpenWhenResumed;
    private boolean mTeamAssignmentQrOpenWhenResumed;
    private boolean mCtfQrOpenWhenResumed;
    private int mCarriedFlagTeam;
    private int mCtfCaptures;
    private final int[] mKnownFlagCarriers = new int[3];
    private final int[] mKnownCtfScores = new int[3];
    private MediaPlayer mFlagSiren;
    private RecoilWifiAutoJoiner mRecoilWifiAutoJoiner;
    private static final long NETWORK_OPTIONS_WIFI_WAIT_MS = 10_000L;
    // Checking Android's already-known connection state is cheap; run this
    // once a second while the player explicitly waits for Network Options.
    // Fresh radio scans remain rate-limited by RecoilWifiAutoJoiner.
    private static final long NETWORK_OPTIONS_WIFI_POLL_MS = 1_000L;
    private final Handler mNetworkOptionsHandler = new Handler(Looper.getMainLooper());
    private Runnable mNetworkOptionsWifiWaitRunnable;
    private long mNetworkOptionsWifiWaitUntil;

    private BluetoothLeScanner mBluetoothLeScanner;
    private BluetoothLeService mBluetoothLeService;

    private Vibrator vibrator = null;

    private static final int MAX_EMPTY_TRIGGER_PULLS = 3; // automatically reloads if the trigger is pulled this many times while empty (for young players)
    private static final long SHIELD_REGEN_DELAY_MILLISECONDS = 4000;
    private static final long SHIELD_REGEN_TICK_MILLISECONDS = 1000;
    private static final int SHIELD_REGEN_TICK_AMOUNT = 1;
    private static final long HEALTH_REGEN_DELAY_MILLISECONDS = 30_000;
    private static final long HEALTH_REGEN_TICK_MILLISECONDS = 1000;
    private static final int HEALTH_REGEN_TICK_AMOUNT = 1;
    private static final long RESPAWN_SHIELD_BOOST_MILLISECONDS = 5000;
    private static final long RESPAWN_PROTECTION_MS = 1_000L;
    private long mRespawnProtectionUntil;

    private boolean mScanning = false;
    private volatile boolean mConnected = false;
    private boolean mCommunicating = false; // Used to make sure that we start receiving telemetry data after initial connection
    private String mDeviceAddress = ""; // MAC address of the tagger
    private static final long GUN_RECONNECT_INTERVAL_MS = 5_000L;
    private Runnable mPrimaryReconnectRunnable;
    private boolean mPrimaryReconnectActive;
    private long mLastPrimaryConnectAttemptAt;
    private boolean mGrenadePairingInProgress;
    private Runnable mGrenadePairingTimeout;
    private byte mPendingGrenadeID;
    private Runnable mGrenadeConfirmTimeout;
    private String mSecondaryDeviceAddress = "";
    private ServiceConnection mSecondaryBLEServiceConnection;
    private BluetoothLeService mSecondaryBluetoothLeService;
    private boolean mSecondaryBLEServiceBound;
    private BluetoothGattCharacteristic mSecondaryTelemetryCharacteristic;
    private BluetoothGattCharacteristic mSecondaryCommandCharacteristic;
    private BluetoothGattCharacteristic mSecondaryConfigCharacteristic;
    private BluetoothGattCharacteristic mSecondaryIdCharacteristic;
    private boolean mSecondaryConnected;
    private boolean mSecondaryCommunicating;
    private byte mSecondaryBlasterType = BLASTER_TYPE_PISTOL;
    private byte mSecondaryCommandID;
    private byte mSecondaryLastShotCount;
    private byte mSecondaryLastTriggerCount;
    private byte mSecondaryLastReloadButtonCount;
    private byte mSecondaryLastThumbButtonCount;
    private byte mSecondaryLastPowerButtonCount;
    private int mSecondaryReloading = RELOADING_STATE_ELIMINATED;
    private int mSecondaryEmptyTriggerCount;
    private byte[] mSecondaryPendingReloadCommand;
    private CountDownTimer mSecondaryReloadTimer;
    private boolean mSecondaryOrdinaryReload;
    private boolean mSecondaryReloadWaitFinished;
    private int mSecondaryReloadWriteRetries;
    private Runnable mSecondaryReloadWriteRetry;
    private final ArrayList<WeaponCandidate> mSecondaryWeaponCandidates = new ArrayList<>();
    private boolean mScanningSecondary;
    private boolean mSecondaryScanPendingPermission;
    private Runnable mSecondaryScanFinish;
    private long mSecondaryTeamCommandAt;
    private long mPrimaryTeamCommandAt;
    private Runnable mSecondaryReconnectRunnable;
    // A first-time scan must not connect to whichever nearby blaster happens to
    // advertise first. Collect viable SRG1 devices briefly, then use a held
    // trigger notification to identify the player's gun if there is a choice.
    private static final long NEW_WEAPON_DISCOVERY_WINDOW_MS = 3_000L;
    private static final long NEW_WEAPON_TRIGGER_PROBE_TIMEOUT_MS = 6_000L;
    private static final long NEW_WEAPON_TRIGGER_RETRY_DELAY_MS = 500L;
    private static final long WEAPON_SYNC_TRIGGER_HINT_DELAY_MS = 2_000L;
    private final Handler mWeaponPairingHandler = new Handler(Looper.getMainLooper());
    private final ArrayList<WeaponCandidate> mNewWeaponCandidates = new ArrayList<>();
    private Runnable mNewWeaponDiscoveryRunnable;
    private Runnable mTriggerProbeConnectRunnable;
    private Runnable mTriggerProbeTimeoutRunnable;
    private Runnable mTriggerProbeRetryRunnable;
    private Runnable mWeaponSyncTriggerHintRunnable;
    private boolean mWeaponSyncTriggerHintShown;
    private boolean mCollectingNewWeaponCandidates;
    private boolean mTriggerPairingActive;
    private int mTriggerProbeIndex = -1;
    private String mTriggerProbeAddress;
    // The Connect Weapon action intentionally clears mDeviceAddress before a
    // first-time scan. Keep the previous saved address separately so a
    // cancelled or unsuccessful chooser cannot make a nearby, unselected gun
    // become the next automatic reconnect target.
    private String mPreviousWeaponAddress = "";
    private AlertDialog mWeaponPairingDialog;
    private BluetoothGattCharacteristic mIdCharacteristic;
    private static byte mLastTeam = 0;
    private int mHitsTaken = 0; // total hits taken regardless of lives
    private static int mHealth = Globals.MAX_HEALTH;
    private static int mShield = Globals.MAX_SHIELDS;
    private int mRespawnShieldBonus;
    private byte mLastShotCount = 0;
    private byte mLastTriggerCount = 0;
    private byte mLastReloadButtonCount = 0;
    private byte mLastPowerButtonCount = 0;
    private byte mLastThumbButtonCount = 0;
    private static int mEliminationCount = 0;
    private static int mEmptyTriggerCount = 0;
    private boolean mStartGameTimer = true;
    private boolean mHasSynchronizedStart;
    private long mSynchronizedStartAt;
    private long mSynchronizedEndAt;
    private long mSynchronizedRoundID;
    // Peer UDP is connectionless, so the activity repeats the listener's
    // nonce check when an asynchronously delivered gameplay event reaches the
    // UI. This closes the gap between a listener validating a datagram and a
    // newer round being started on the main thread.
    private String mActivePeerRoundToken;
    private static boolean mHasLivesLimit = false;
    private static int mLives = 0;

    private static final class WeaponCandidate {
        final String address;
        final String name;

        WeaponCandidate(String address, String name) {
            this.address = address;
            this.name = name == null || name.trim().isEmpty() ? "SRG1" : name.trim();
        }
    }

    private final GunHitHistory[] mGunHitHistory = {new GunHitHistory(), new GunHitHistory()};
    private final long[] mLastGunTelemetryLife = {-1, -1};

    private final GunBattery mGunBattery = new GunBattery(SystemClock::elapsedRealtime);
    private final GunBattery mSecondGunBattery = new GunBattery(SystemClock::elapsedRealtime);
    private final GunPowerMode[] mGunPowerModes = {new GunPowerMode(), new GunPowerMode()};
    private final String[] mGunPowerAddresses = new String[2];
    private final String[] mGunPowerPreferenceKeys = new String[2];
    private final int[] mLowPowerWriteAttempts = new int[2];
    private static final int MAX_LOW_POWER_WRITE_ATTEMPTS = 3;
    private int mBatteryDrawableRes;
    private final GunBattery.Level[] mDisplayedBatteryLevels = {
            GunBattery.Level.UNKNOWN, GunBattery.Level.UNKNOWN};
    private final int[] mDisplayedBatteryVoltages = {
            GunBattery.VOLTAGE_UNKNOWN, GunBattery.VOLTAGE_UNKNOWN};
    private final long[] mBatteryDiagnosticAt = new long[2];
    private boolean mBatteryDiagnosticsEnabled;

    private static final byte BLASTER_TYPE_PISTOL = (byte)2;
    private static final byte BLASTER_TYPE_RIFLE = (byte)1;
    private static byte mBlasterType = BLASTER_TYPE_PISTOL;

    // Gameplay effects can happen on every shot.  Keep a small, preloaded pool instead of
    // constructing a native MediaPlayer for each effect.
    private static final int[] SOUND_RESOURCES = {
            R.raw.beep, R.raw.empty, R.raw.eliminated, R.raw.hit,
            R.raw.reload, R.raw.score, R.raw.shootingshort, R.raw.spawn
    };
    private final Object mSoundLock = new Object();
    private final SparseIntArray mSoundIds = new SparseIntArray();
    private final SparseBooleanArray mLoadedSoundIds = new SparseBooleanArray();
    private SoundPool mSoundPool;
    private volatile TextToSpeech mCountdownSpeech;
    private volatile boolean mCountdownSpeechReady;
    private Voice mDefaultSpeechVoice;
    private Voice mKillStreakSpeechVoice;
    private Map<String, String> mBundledAnnouncementAudioKeys = new HashMap<>();
    private volatile int mLastSpokenGameStartSecond = Integer.MAX_VALUE;
    private CountdownClosingAudio mGameStartClosingAudio;
    private long mGameStartClosingDurationMs = GameStartCountdown.ENDING_VOICE_MS;
    private Runnable mGameStartClosingVoice;
    private long mGameStartClosingVoiceAt = -1;
    private boolean mRoundStartVoicePending;
    private long mGameStartClosingPreparationGeneration;
    private final ArrayDeque<Integer> mPendingVoicePrompts = new ArrayDeque<>();
    private final KillStreakVoice mKillStreakVoice = new KillStreakVoice(new Random());
    private final InactivityVoice mInactivityVoice = new InactivityVoice(new Random());
    private final StationaryGpsTracker mStationaryGpsTracker = new StationaryGpsTracker();
    private long mNextGameStartAllowedAt;
    private long mLocalGameStartAt;
    private long mLocalRoundStartedAt = -1;
    private volatile boolean mRespawnQrVoiceReminderActive;
    private static final long SYNCHRONIZED_COUNTDOWN_TICK_MS = 100;
    private static final String GAME_START_COUNTDOWN_UTTERANCE_ID = "simplecoil-game-start";
    private static final String GAME_START_COUNTDOWN_FINISHED_UTTERANCE_ID =
            "simplecoil-game-start-finished";
    private static final String ROUND_START_UTTERANCE_ID = "simplecoil-round-start";
    private static final String ROUND_END_UTTERANCE_ID = "simplecoil-round-end";
    private static final String KILL_STREAK_UTTERANCE_ID = "simplecoil-kill-streak";
    static final long KILL_STREAK_FOLLOWUP_DELAY_MS = 1_000;
    private static final String KILL_STREAK_PAUSE_UTTERANCE_ID =
            "simplecoil-kill-streak-pause";
    private static final String ENEMY_DESTROYED_UTTERANCE_ID = "simplecoil-enemy-destroyed";
    private static final long RESPAWN_QR_VOICE_REMINDER_INTERVAL_MS = 5_000;
    private static final String RESPAWN_QR_VOICE_REMINDER_UTTERANCE_ID = "simplecoil-respawn-qr";
    private static final long RELOAD_VOICE_REMINDER_INTERVAL_MS = 3_000;
    private static final String RELOAD_VOICE_REMINDER_UTTERANCE_ID = "simplecoil-reload";
    private volatile boolean mReloadVoiceReminderActive;
    static final long INACTIVITY_FIRST_REMINDER_MS = 40_000;
    static final long INACTIVITY_REPEAT_REMINDER_MS = 10_000;
    private static final float INACTIVITY_GPS_MOVEMENT_METERS = 3.0f;
    private static final String INACTIVITY_REMINDER_UTTERANCE_ID = "simplecoil-inactivity";
    private boolean mInactivityReminderActive;
    private long mNextInactivityReminderAt;
    private double mInactivityGpsLatitude = Double.NaN;
    private double mInactivityGpsLongitude = Double.NaN;
    private boolean mInactivityUsesGps;
    private float mInactivityGpsAccuracyMeters = Float.NaN;
    private long mInactivityLastGpsSampleElapsedMs = -1;
    private final Runnable mRespawnQrVoiceReminder = new Runnable() {
        @Override
        public void run() {
            if (!shouldAnnounceRespawnQrReminder()) {
                stopRespawnQrVoiceReminder();
                return;
            }
            announceRespawnQrReminder();
            scheduleRespawnQrVoiceReminder(RESPAWN_QR_VOICE_REMINDER_INTERVAL_MS);
        }
    };
    private final Runnable mReloadVoiceReminder = new Runnable() {
        @Override
        public void run() {
            if (!shouldAnnounceReloadReminder()) {
                stopReloadVoiceReminder();
                return;
            }
            announceReloadReminder();
            scheduleReloadVoiceReminder(RELOAD_VOICE_REMINDER_INTERVAL_MS);
        }
    };
    private final Runnable mInactivityVoiceReminder = new Runnable() {
        @Override
        public void run() {
            if (!shouldAnnounceInactivityReminder()) {
                stopInactivityVoiceReminder();
                return;
            }
            long now = SystemClock.elapsedRealtime();
            // A once-good fix can expire without another location broadcast.
            refreshInactivityGpsMode(now);
            if (now < mNextInactivityReminderAt) {
                scheduleInactivityVoiceReminder(mNextInactivityReminderAt - now);
                return;
            }
            announceInactivityReminder();
            mNextInactivityReminderAt = now + INACTIVITY_REPEAT_REMINDER_MS;
            scheduleInactivityVoiceReminder(INACTIVITY_REPEAT_REMINDER_MS);
        }
    };

    private static final int REQUEST_CODE_LOCATION_PERMISSIONS = 1022;
    private static final int REQUEST_CODE_BLUETOOTH_PERMISSIONS = 1023;

    private static final byte COMMAND_ID_INCREMENT = (byte) 0x10;
    private static byte mCommandID = (byte) 0x00;

    /* Reloading is done in 2 stages. The first stage effectively tells the tagger that it can't
       shoot anymore. We also use this state when the player is eliminated so they can't shoot while
       out of the game. At the second stage, we tell the tagger how many shots it now has. With a
       normal reload sequence, we wait until the tagger has received the first stage command and
       we automatically start a timer thread to finish the reload after the reload wait timer is up.
       We don't want this timer to run/finish if the player is eliminated, hence the eliminated
       state here. */
    private static final int RELOADING_STATE_NONE = 0;
    private static final int RELOADING_STATE_STARTED = 1;
    private static final int RELOADING_STATE_FINISHING = 2;
    private static final int RELOADING_STATE_ELIMINATED = 3;
    // An initial round refill has no magazine-change delay: do both writes
    // during the countdown, not when the shared start deadline arrives.
    private static final int RELOADING_STATE_ROUND_START = 4;
    private static final int COUNTDOWN_RELOAD_MAX_ATTEMPTS = 3;
    private static final long COUNTDOWN_RELOAD_RETRY_MS = 1000L;
    private int mCountdownPrimaryReloadAttempts;
    private int mCountdownSecondaryReloadAttempts;
    private long mCountdownPrimaryReloadRetryAt;
    private long mCountdownSecondaryReloadRetryAt;
    /** The original zombie becomes vulnerable after earning this many kills. */
    private static final int ORIGINAL_ZOMBIE_PROTECTED_KILLS = 2;
    private int mReloading = RELOADING_STATE_ELIMINATED;
    private byte[] mPendingReloadCommand;
    private boolean mOrdinaryReload;
    private boolean mReloadWaitFinished;
    private int mReloadWriteRetries;
    private Runnable mReloadWriteRetry;
    private static final int RELOAD_WRITE_MAX_RETRIES = 2;
    private static final long RELOAD_WRITE_RETRY_MS = 250;

    private int mCurrentShotMode = Globals.SHOT_MODE_SINGLE;
    private boolean mBossWeaponInitialized = false;

    // Requested recoil; each gun's battery protection determines its effective state.
    private boolean mRecoilEnabled = true;

    private BluetoothGattCharacteristic mTelemetryCharacteristic = null;
    private BluetoothGattCharacteristic mCommandCharacteristic = null;
    private BluetoothGattCharacteristic mConfigCharacteristic = null;

    public final static int RECOIL_OFFSET_BUTTONS = 2;
    public final static int RECOIL_OFFSET_RELOAD_TRIGGER_COUNTER = 3;
    public final static int RECOIL_OFFSET_THUMB_COUNTER = 4;
    public final static int RECOIL_OFFSET_POWER_COUNTER = 5;
    public final static int RECOIL_OFFSET_BATTERY_LEVEL = 7;
    public final static int RECOIL_OFFSET_HIT_BY1_SHOTID = 8;
    public final static int RECOIL_OFFSET_HIT_BY1 = 9;
    public final static int RECOIL_OFFSET_HIT_BY1_SENSOR = 10;
    public final static int RECOIL_OFFSET_HIT_BY2_SHOTID = 11;
    public final static int RECOIL_OFFSET_HIT_BY2 = 12;
    public final static int RECOIL_OFFSET_HIT_BY2_SENSOR = 13;
    public final static int RECOIL_OFFSET_TEAM = 1;
    public final static int RECOIL_OFFSET_SHOTS_REMAINING = 14;
    public final static int RECOIL_OFFSET_STATUS = 15;

    public final static int RECOIL_TRIGGER_BIT = 0x01;
    static final int HIT_SENSOR_EXTERNAL = 0x08;
    static final int HIT_SENSOR_CENTER = 0x04;
    static final int HIT_SENSOR_LEFT = 0x02;
    static final int HIT_SENSOR_RIGHT = 0x01;
    static final int INCOMING_HIT_DIRECTION_CENTER = 0;
    static final int INCOMING_HIT_DIRECTION_LEFT = 1;
    static final int INCOMING_HIT_DIRECTION_RIGHT = 2;
    public final static int RECOIL_RELOAD_BIT = 0x02;
    public final static int RECOIL_THUMB_BIT = 0x04;
    public final static int RECOIL_POWER_BIT = 0x10;

    private static final byte WEAPON_PROFILE = (byte)0x00;

    // Keep game phones focused on the match. IMMERSIVE_STICKY makes a swipe
    // reveal Android's system controls only temporarily; it is intentionally
    // not a kiosk lock, so the player can still leave through Android when
    // necessary.
    private static final int GAME_LOCK_SYSTEM_UI_FLAGS = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            | View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE;

    // Field games normally use the Recoil hub. Keep networking ready by
    // default; a player can still explicitly disable it for a local game.
    private boolean mUseNetwork = true;
    // An invitation joins a dedicated round as a player, never as a host. Its
    // in-game control must therefore leave the player session rather than
    // broadcasting an ENDGAME for everyone else.
    private boolean mJoinedFromGameInvite;
    private int mScore = 0;
    private int mTeamScore = 0;
    private double mLastGpsLatitude = Double.NaN;
    private double mLastGpsLongitude = Double.NaN;
    private long mLastGpsFixElapsedMs = -1;
    private boolean mLastGpsHasAccuracy;
    private float mLastGpsAccuracyMeters = Float.NaN;
    private String mLastGpsProvider;
    private boolean mLastGpsHasMeasurementTime;

    private static int boundedCounter(int value, int maximum) {
        return Math.max(0, Math.min(maximum, value));
    }

    private static int incrementCounter(int value, int maximum) {
        value = boundedCounter(value, maximum);
        return value == maximum ? maximum : value + 1;
    }

    // Hosts also broadcast scoreboard snapshots after edits and round changes.
    // Only a recent explicit tap may open the modal player list.
    private long mPlayerDataRequestedUntil;
    private final AtomicBoolean mPlayerDataDialogActive = new AtomicBoolean();
    private volatile boolean mReady = false;
    private int mNetworkTeam = 0;
    private boolean mIsServer = false;
    private long mLastShotFired = 0; // to reduce shots fired message spam
    private long mLastHitMessage = 0; // to reduce hit/out message spam
    // A downed player can acknowledge each opponent independently without a
    // full-auto blaster flooding the local Wi-Fi network.
    private final long[] mLastAlreadyDeadFeedbackAt = new long[Globals.MAX_PLAYER_ID + 1];

    // Grenade stuff
    private static final byte GRENADE_DAMAGE = (byte) 0x01;
    private static final byte GRENADE_NEW_PAIR = (byte) 0x0E;
    private static final byte GRENADE_PAIR_ID = (byte) 0x0F;
    private static final byte GRENADE_DISARM = (byte) 0x0D;

    /* We run a continuous handler in the background while the tagger is connected to monitor the
       connection status. Simply put, we set connectionTestHandler to false every time the handler
       runs. Every time we receive telemetry data, we set connectionTestHandler back to true. When
       the handler runs again, if connectionTestHandler is still false, then the tagger has
       disconnected without us knowing. */
    private Handler connectionTestHandler;
    private Runnable mConnectionTestRunnable;
    private static final int CONNECTION_TEST_INTERVAL_MILLISECONDS = 5000;
    private volatile boolean mConnectionTest = false;

    /* We run a single handler to check and see if we have connected to a weapon within 30 seconds */
    private static final int CONNECTION_FAIL_TEST_INTERVAL_MILLISECONDS = 30000;

    private static final int HIT_VIBRATE_DURATION_MILLISECONDS = 250;
    // If you change these durations you will also need to change the duration in the res/anim/fadeout xml files to match
    private static final int HIT_ANIMATION_DURATION_MILLISECONDS = 400;
    private static final int COMBAT_FEEDBACK_DURATION_MILLISECONDS = 650;
    private static final int ELIMINATED_ANIMATION_DURATION_MILLISECONDS = 800;

    // Code to manage Service lifecycle.
    private ServiceConnection mBLEServiceConnection = null;
    private boolean mBLEServiceBound = false;

    private SharedPreferences sharedPreferences = null;
    public static final String PREF_NAME = "SimpleCoil";
    private static final String PREF_PLAYER_NAME = "PlayerName";
    private static final String DEFAULT_PLAYER_NAME = "Player";
    private static final String PREF_PLAYER_ID = "PlayerID";
    static final String PREF_FIRING_MODE = "FiringMode";
    private static final String PREF_SHOT_MODE = "ShotMode";
    private static final String PREF_RECOIL_ENABLED = "RecoilEnabled";
    static final String PREF_GUN_LOW_POWER_PREFIX = "GunLowPower_";
    static final String PREF_VIBRATE_ON_HIT = "VibrateOnHit";
    public static final String PREF_GAME_MODE = "GameMode";
    public static final String PREF_TOURNAMENT_MODE = "TournamentMode";
    public static final String PREF_BALANCED_MODE = "BalancedRandomMode";
    public static final String PREF_BALANCED_QR = "BalancedRandomRequireQr";
    public static final String PREF_BOSS_MODE = "BossMode";
    public static final String PREF_CTF_MODE = "CaptureTheFlagMode";
    public static final String PREF_INFECTION_MODE = "InfectionMode";
    public static final String PREF_POWERUP_QR_REQUIRED = "PowerupQrRequired";
    public static final String PREF_RESPAWN_QR_ENABLED = "RespawnQrEnabled";
    public static final String PREF_GRENADE_DAMAGE = "GrenadeDamage";
    static final String PREF_PHONE_HOSTING_ENABLED = "PhoneHostingEnabled";
    public static final String PREF_LIMIT_TIME = "TimeLimit";
    public static final String PREF_LIMIT_LIVES = "LivesLimit";
    public static final String PREF_LIMIT_SCORE = "ScoreLimit";
    public static final String PREF_DEVICE_ADDRESS = "DeviceAddress";
    private static final String PREF_SECONDARY_DEVICE_ADDRESS = "BossSecondDeviceAddress";
    // New installs begin with a bounded round; players can still select
    // Unlimited from the Game Limit menu.
    static final int DEFAULT_TIME_LIMIT_MINUTES = 5;

    private static void discardMalformedPreference(SharedPreferences preferences, String key,
                                                   ClassCastException exception) {
        Log.w(TAG, "Ignoring malformed saved preference " + key, exception);
        preferences.edit().remove(key).apply();
    }

    static String readStringPreference(SharedPreferences preferences, String key, String fallback) {
        try {
            String value = preferences.getString(key, fallback);
            return value == null ? fallback : value;
        } catch (ClassCastException e) {
            discardMalformedPreference(preferences, key, e);
            return fallback;
        }
    }

    static int readIntPreference(SharedPreferences preferences, String key, int fallback) {
        try {
            return preferences.getInt(key, fallback);
        } catch (ClassCastException e) {
            discardMalformedPreference(preferences, key, e);
            return fallback;
        }
    }

    static boolean readBooleanPreference(SharedPreferences preferences, String key, boolean fallback) {
        try {
            return preferences.getBoolean(key, fallback);
        } catch (ClassCastException e) {
            discardMalformedPreference(preferences, key, e);
            return fallback;
        }
    }

    static String normalizePlayerName(String playerName) {
        return TcpJson.isValidPlayerName(playerName) ? playerName : DEFAULT_PLAYER_NAME;
    }

    static String normalizeBluetoothAddress(String address) {
        if (address == null)
            return "";
        String normalized = address.trim().toUpperCase(Locale.US);
        return BluetoothAdapter.checkBluetoothAddress(normalized) ? normalized : "";
    }

    private void restoreSavedProfile() {
        mPhoneHostingEnabled = readBooleanPreference(sharedPreferences, PREF_PHONE_HOSTING_ENABLED, true);
        String savedPlayerName = readStringPreference(sharedPreferences, PREF_PLAYER_NAME, DEFAULT_PLAYER_NAME);
        String playerName = normalizePlayerName(savedPlayerName);
        String savedDeviceAddress = readStringPreference(sharedPreferences, PREF_DEVICE_ADDRESS, "");
        String deviceAddress = normalizeBluetoothAddress(savedDeviceAddress);
        String savedSecondaryAddress = readStringPreference(sharedPreferences,
                PREF_SECONDARY_DEVICE_ADDRESS, "");
        String secondaryAddress = normalizeBluetoothAddress(savedSecondaryAddress);
        if (secondaryAddress.equals(deviceAddress))
            secondaryAddress = "";
        Globals.getInstance().mPlayerName = playerName;
        mDeviceAddress = deviceAddress;
        mSecondaryDeviceAddress = secondaryAddress;
        if (!playerName.equals(savedPlayerName) || !deviceAddress.equals(savedDeviceAddress)
                || !secondaryAddress.equals(savedSecondaryAddress)) {
            SharedPreferences.Editor editor = sharedPreferences.edit();
            editor.putString(PREF_PLAYER_NAME, playerName);
            editor.putString(PREF_DEVICE_ADDRESS, deviceAddress);
            editor.putString(PREF_SECONDARY_DEVICE_ADDRESS, secondaryAddress);
            editor.apply();
        }
    }

    private void setupBLEServiceConnection() {
        if (mBLEServiceBound) return;
        mBLEServiceConnection = createBLEServiceConnection();
        Intent gattServiceIntent = new Intent(getBaseContext(), BluetoothLeService.class);
        mBLEServiceBound = bindService(gattServiceIntent, mBLEServiceConnection, BIND_AUTO_CREATE);
        if (!mBLEServiceBound)
            mBLEServiceConnection = null;
    }

    private ServiceConnection createBLEServiceConnection() {
        return new ServiceConnection() {

            @Override
            public void onServiceConnected(ComponentName componentName, IBinder service) {
                if (mBLEServiceConnection != this || !mBLEServiceBound || isFinishing() || isDestroyed())
                    return;
                mBluetoothLeService = ((BluetoothLeService.LocalBinder) service).getService();
                if (!mBluetoothLeService.initialize()) {
                    Log.e(TAG, "Unable to initialize Bluetooth");
                    finish();
                    return;
                }
                // Automatically connects to the device upon successful start-up initialization.
                if (!mBluetoothLeService.connect(mDeviceAddress)) {
                    Log.w(TAG, "Unable to start Bluetooth connection");
                    handleDisconnect();
                    return;
                }
                // Probe connections in the multi-gun chooser are deliberately
                // temporary. Do not replace the saved blaster until its held
                // trigger identifies it as the player's selection.
                if (!mTriggerPairingActive) {
                    SharedPreferences.Editor editor = sharedPreferences.edit();
                    editor.putString(PREF_DEVICE_ADDRESS, mDeviceAddress);
                    editor.apply();
                }
            }

            @Override
            public void onServiceDisconnected(ComponentName componentName) {
                if (mBLEServiceConnection != this || !mBLEServiceBound)
                    return;
                mBluetoothLeService = null;
                handleDisconnect();
            }
        };
    }

    private void setupSecondaryBLEServiceConnection() {
        if (mSecondaryBLEServiceBound || !isLocalBoss() || mSecondaryDeviceAddress.isEmpty()
                || mSecondaryDeviceAddress.equals(mDeviceAddress) || isFinishing() || isDestroyed())
            return;
        mSecondaryBLEServiceConnection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                if (mSecondaryBLEServiceConnection != this || !mSecondaryBLEServiceBound
                        || !isLocalBoss() || isFinishing() || isDestroyed())
                    return;
                mSecondaryBluetoothLeService =
                        ((BluetoothLeService.LocalBinder) binder).getService();
                if (!mSecondaryBluetoothLeService.initialize()
                        || !mSecondaryBluetoothLeService.connect(mSecondaryDeviceAddress)) {
                    Log.w(TAG, "Unable to connect second boss gun");
                    resetSecondaryBluetoothServices();
                }
                scheduleSecondaryReconnect();
                updateSecondGunControls();
            }

            @Override public void onServiceDisconnected(ComponentName name) {
                if (mSecondaryBLEServiceConnection != this)
                    return;
                mSecondaryBluetoothLeService = null;
                resetSecondaryBluetoothServices();
                scheduleSecondaryReconnect();
            }
        };
        mSecondaryBLEServiceBound = bindService(
                new Intent(this, BossSecondaryBluetoothLeService.class),
                mSecondaryBLEServiceConnection, BIND_AUTO_CREATE);
        if (!mSecondaryBLEServiceBound)
            mSecondaryBLEServiceConnection = null;
        updateSecondGunControls();
    }

    private void resetSecondaryBluetoothServices() {
        mGunHitHistory[1].reset();
        clearReloadRecovery(true);
        if (mSecondaryReconnectRunnable != null) {
            mWeaponPairingHandler.removeCallbacks(mSecondaryReconnectRunnable);
            mSecondaryReconnectRunnable = null;
        }
        if (mSecondaryReloadTimer != null) {
            mSecondaryReloadTimer.cancel();
            mSecondaryReloadTimer = null;
        }
        mSecondaryPendingReloadCommand = null;
        mSecondaryReloading = RELOADING_STATE_ELIMINATED;
        mSecondaryConnected = false;
        mSecondaryCommunicating = false;
        resetBatteryLevel(true);
        mSecondaryTelemetryCharacteristic = null;
        mSecondaryCommandCharacteristic = null;
        mSecondaryConfigCharacteristic = null;
        mSecondaryIdCharacteristic = null;
        if (mSecondaryBluetoothLeService != null)
            mSecondaryBluetoothLeService.close();
        if (mSecondaryBLEServiceBound && mSecondaryBLEServiceConnection != null) {
            try {
                unbindService(mSecondaryBLEServiceConnection);
            } catch (IllegalArgumentException e) {
                Log.w(TAG, "Second boss gun service was already unbound", e);
            }
        }
        mSecondaryBLEServiceBound = false;
        mSecondaryBLEServiceConnection = null;
        mSecondaryBluetoothLeService = null;
        updateSecondGunControls();
    }

    private void scheduleSecondaryReconnect() {
        if (mSecondaryReconnectRunnable != null || !keepGunSessionRunning()
                || !isLocalBoss() || mSecondaryDeviceAddress.isEmpty()
                || mSecondaryDeviceAddress.equals(mDeviceAddress) || mSecondaryConnected
                || isFinishing() || isDestroyed())
            return;
        mSecondaryReconnectRunnable = () -> {
            mSecondaryReconnectRunnable = null;
            if (!keepGunSessionRunning() || !isLocalBoss() || mSecondaryConnected
                    || mSecondaryDeviceAddress.isEmpty() || isFinishing() || isDestroyed())
                return;
            if (mSecondaryBluetoothLeService == null) {
                setupSecondaryBLEServiceConnection();
            } else if (!mSecondaryBluetoothLeService.connect(mSecondaryDeviceAddress)) {
                resetSecondaryBluetoothServices();
                setupSecondaryBLEServiceConnection();
            }
            scheduleSecondaryReconnect();
        };
        mWeaponPairingHandler.postDelayed(mSecondaryReconnectRunnable, GUN_RECONNECT_INTERVAL_MS);
    }

    // Code to manage Service lifecycle.
    private ServiceConnection mUDPServiceConnection = null;
    private UDPListenerService mUDPListenerService = null;
    private boolean mUDPServiceBound = false;

    private void setupUDPServiceConnection() {
        if (mUDPServiceBound) return;
        mUDPServiceConnection = createUDPServiceConnection();
        Intent udpServiceIntent = new Intent(getBaseContext(), UDPListenerService.class);
        startService(udpServiceIntent);
        mUDPServiceBound = bindService(udpServiceIntent, mUDPServiceConnection, BIND_AUTO_CREATE);
        if (!mUDPServiceBound)
            mUDPServiceConnection = null;
    }

    private ServiceConnection createUDPServiceConnection() {
        return new ServiceConnection() {

            @Override
            public void onServiceConnected(ComponentName componentName, IBinder service) {
                if (mUDPServiceConnection != this || !mUDPServiceBound || isFinishing() || isDestroyed())
                    return;
                mUDPListenerService = ((UDPListenerService.LocalBinder) service).getService();
                startPeerUdpServerIfTcpReady();
                consumePendingServerEvent();
                startGameInviteListening();
            }

            @Override
            public void onServiceDisconnected(ComponentName componentName) {
                if (mUDPServiceConnection != this || !mUDPServiceBound || isFinishing() || isDestroyed())
                    return;
                mReady = false;
                setReady(false);
                mIsServer = false;
                if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
                    endGame();
                mUDPListenerService = null;
                mPeerUdpServerStarting = false;
            }
        };
    }

    private TcpClient mTcpClient = null;
    private ServiceConnection mTcpClientServiceConnection = null;
    private boolean mTcpClientServiceBound = false;
    private boolean mGattReceiverRegistered;
    private boolean mBluetoothReceiverRegistered;
    private boolean mNetworkReceiverRegistered = false;

    private TcpServer mTcpServer = null;
    private ServiceConnection mTcpServerServiceConnection = null;
    private boolean mTcpServerServiceBound = false;
    // Peer hosts must not announce a lobby until their TCP listener has bound.
    private boolean mPeerHostCreationPending;
    private boolean mPeerUdpServerStarting;
    // A standalone laptop has announced that it is replacing this idle peer
    // lobby. SERVERREPLY completes UDP discovery before TCP is restarted.
    private boolean mLobbyTakeoverPending;
    private long mResumePeerHostSince = -1;
    private boolean mManualPhoneHost;
    private boolean mPhoneHostingEnabled = true;
    private long mManualHostSelectedAt = -1;
    private long mLobbyConnectionDeadline;
    private InetAddress mLobbyTarget;
    private final SharedLobby mSharedLobby = new SharedLobby();
    private MatchSessionLock mMatchSession = new MatchSessionLock(null, null);
    private SharedPreferences mMatchSessionPreferences;

    private void saveMatchSession() {
        if (mMatchSessionPreferences != null)
            mMatchSessionPreferences.edit().putString("host", mMatchSession.host())
                    .putString("token", mMatchSession.token()).putBoolean("owner", mIsServer).commit();
    }

    private void rememberMatch(InetAddress host, String token) {
        String previousHost = mMatchSession.host(), previousToken = mMatchSession.token();
        if (host != null && mMatchSession.join(host.getHostAddress(), token)
                && (!previousHost.equals(mMatchSession.host()) || !previousToken.equals(mMatchSession.token())))
            saveMatchSession();
    }

    private void releaseMatch() {
        if (!mMatchSession.active()) return;
        mMatchSession.clear();
        saveMatchSession();
    }

    private boolean allowsMatchHost(InetAddress host) {
        return mMatchSession.allowsHost(host == null ? null : host.getHostAddress());
    }
    private final Handler mLobbyHandler = new Handler(Looper.getMainLooper());
    private long mLobbySearchStartedAt;
    private long mLobbyNextDiscoveryAt;
    private boolean mLobbyJoined;
    private String mLobbyNetworkAddress;
    private long mLobbyNetworkLostAt = -1;
    private String mLobbyRosterSignature;
    private String mLobbyWeaponAssignment;
    private LastGameStats mLastGameStats;
    private boolean mLastGameStatsLoaded;
    private String mRoundAnalyticsToken;
    private int mRoundShots;
    private int mRoundConfirmations;
    private int mRoundSkillBefore = 100;
    private final RoundStatistics.Streaks mRoundStreaks = new RoundStatistics.Streaks();
    private boolean mPeerOrderedEndPending;
    private boolean mPeerOrderedEndDelivered;
    private int mPeerOrderedEndTeam;
    private GameOutcome.Result mPeerOrderedEndOutcome;
    private boolean mClientRoundEndPending;
    private boolean mClientRoundEndDelivered;
    private String mClientRoundEndToken;
    private int mClientRoundEndTeam;
    private GameOutcome.Result mClientRoundEndOutcome;
    private GameOutcome.Result mClientFinalScoreboardOutcome;
    private Runnable mClientRoundEndTimeout;
    private String mLobbyNotice;
    private final Runnable mLobbyPulse = new Runnable() {
        @Override public void run() {
            if (!keepGunSessionRunning())
                return;
            recoverCompletedReloadWrites();
            if (!mActivityResumed) {
                if (mReady || mMatchSession.active()
                        || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) updateSharedLobby();
                publishHostBatteryStatus();
                mLobbyHandler.postDelayed(this, 1_000);
                return;
            }
            updateSharedLobby();
            if (Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING
                    && Globals.getInstance().mPowerupQrRequired != 0) {
                updatePowerupScanButton();
                if (mPowerupQrProgress.progressCount(effectivePowerupRequired()) >= effectivePowerupRequired())
                    grantRandomPowerup();
            }
            renderLobby();
            mLobbyHandler.postDelayed(this, 1_000);
        }
    };

    private boolean keepGunSessionRunning() {
        return !isFinishing() && !isDestroyed() && (mActivityResumed || mConnected || mCommunicating
                || mPrimaryReconnectActive || mSecondaryConnected || mSecondaryCommunicating
                || mReady || mMatchSession.active() || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE);
    }

    private void initializeLobbyScreen() {
        findViewById(R.id.lobby_event_button).setOnClickListener(view -> mEventKiosk.showOrganizerUnlock());
        findViewById(R.id.lobby_event_button).setOnLongClickListener(view -> {mEventKiosk.retryPinning();return true;});
        if (getSupportActionBar() != null)
            getSupportActionBar().hide();
        // The shared lobby guides gun pairing before Wi-Fi setup.
        mStartWizardShown = true;
        findViewById(R.id.lobby_action_bar).addOnLayoutChangeListener(
                (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                        updateLobbyContentInset());
        findViewById(R.id.lobby_wifi_button).setOnClickListener(v -> showLobbyWifiOptions());
        findViewById(R.id.lobby_host_button).setOnClickListener(v -> toggleManualPhoneHost());
        findViewById(R.id.lobby_host_banner).setOnClickListener(v -> showStopHostingDialog());
        findViewById(R.id.lobby_name_button).setOnClickListener(v -> requestPlayerName());
        findViewById(R.id.lobby_grenade_confirm_button).setOnClickListener(v -> confirmGrenadePairing());
        findViewById(R.id.lobby_gun_button).setOnClickListener(v -> {
            if (mCommunicating) showLobbyEquipment();
            else toggleLobbyPairing();
        });
        findViewById(R.id.lobby_team_button).setOnClickListener(v -> showLobbyTeams());
        findViewById(R.id.lobby_scan_button).setOnClickListener(v -> openTeamAssignmentQrScanner());
        findViewById(R.id.lobby_mode_button).setOnClickListener(this::showGameModeMenu);
        findViewById(R.id.lobby_rules_button).setOnClickListener(v -> showLobbyMatchOptions());
        findViewById(R.id.lobby_rebalance_button).setOnClickListener(v -> rebalanceLobbyTeams());
        findViewById(R.id.lobby_more_button).setOnClickListener(v -> showLobbyAdvanced());
        findViewById(R.id.lobby_primary_button).setOnClickListener(v -> {
            if (mUseNetwork && (Globals.getInstance().mLobbyRoundActive
                    || Globals.getInstance().mWaitingForLobbyRoundEnd)) {
                if (!mCommunicating) toggleLobbyPairing();
                else openTeamAssignmentQrScanner();
            } else if (mUseNetwork && ((!mIsServer && Globals.getInstance().mLocalLobbyBenched)
                    || Globals.getInstance().mLobbyRoundActive)) {
                return;
            } else if (!mCommunicating) {
                toggleLobbyPairing();
            } else if (mUseNetwork && !isGameNetworkAvailable()) {
                showLobbyWifiOptions();
            } else if (!mUseNetwork || mIsServer) {
                mStartGameButton.performClick();
            }
            renderLobby();
        });
        if (Globals.getInstance().mPlayerID <= 0) {
            Globals.getInstance().mPlayerID = 1;
            setTeam();
        }
        renderLobby();
    }

    private boolean isLobbyPairingBusy() {
        return !mCommunicating && (mPrimaryReconnectActive || mScanning || mConnected || mTriggerPairingActive
                || mCollectingNewWeaponCandidates);
    }

    private void toggleLobbyPairing() {
        if (AdbUpdateReceiver.held()) return;
        if (isLobbyPairingBusy()) {
            cancelPrimaryReconnect();
            cancelNewWeaponPairing();
            returnFromNewWeaponPairing();
        } else {
            (mDeviceAddress.isEmpty() ? mConnectButton : mReconnectButton).performClick();
        }
        renderLobby();
    }

    private CharSequence lobbyGunStatus() {
        if (mCommunicating) return getString(R.string.lobby_gun_ready);
        if (mTriggerPairingActive || mWeaponSyncTriggerHintShown)
            return getString(R.string.connect_status_hold_trigger);
        TextView detailed = findViewById(R.id.connect_status_tv);
        if (detailed != null && !android.text.TextUtils.isEmpty(detailed.getText()))
            return detailed.getText();
        return getString(R.string.lobby_gun_missing);
    }

    private void showLobbyWifiOptions() {
        if (eventControlsRestricted()) {mEventKiosk.showOrganizerUnlock();return;}
        new AlertDialog.Builder(this).setTitle(R.string.lobby_connection_options)
                .setItems(new String[]{getString(R.string.lobby_wifi_settings),
                        getString(R.string.lobby_phone_hotspot), getString(R.string.lobby_retry),
                        getString(R.string.lobby_practice_no_wifi)},
                        (dialog, which) -> {
                            if (which == 3) {
                                setLobbyPracticeMode();
                                return;
                            }
                            setLobbyNetworkMode(which == 1);
                            if (which == 0)
                                startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
                            else if (which == 1)
                                openPhoneHotspotSettings();
                            else if (mRecoilWifiAutoJoiner != null)
                                mRecoilWifiAutoJoiner.scanAndJoinNow();
                        }).setNegativeButton(R.string.cancel, null).show();
    }

    private void setLobbyPracticeMode() {
        if (mMatchSession.active()) return;
        leaveSharedLobby();
        clearManualPhoneHost();
        mUseNetwork = false;
        mUseHubAutoJoin = false;
        mPhoneHubMode = false;
        mLobbyNotice = null;
        if (mGameInviteDialog != null)
            dismissGameInvite(mGameInviteDialog, mPendingGameInviteID, true);
        if (mRecoilWifiAutoJoiner != null)
            mRecoilWifiAutoJoiner.stop();
        cancelNetworkOptionsWifiWait();
        mUseNetworkingButton.setText(R.string.use_network_button);
        displayAllNetworkingOptions(false);
        setNetworkMenu(NETWORK_TYPE_ENABLED);
        renderLobby();
    }

    private void setLobbyNetworkMode(boolean phoneHub) {
        mUseNetwork = true;
        mUseHubAutoJoin = !phoneHub;
        mPhoneHubMode = phoneHub;
        mLobbyNotice = null;
        if (mRecoilWifiAutoJoiner != null) {
            if (mUseHubAutoJoin) mRecoilWifiAutoJoiner.start();
            else mRecoilWifiAutoJoiner.stop();
        }
        mUseNetworkingButton.setText(R.string.network_menu_button);
        displayAllNetworkingOptions(true);
        setNetworkMenu(NETWORK_TYPE_ENABLED);
        startGameInviteListening();
        renderLobby();
    }

    private void showLobbyEquipment() {
        new AlertDialog.Builder(this).setTitle(R.string.lobby_change_gun)
                .setItems(new String[]{getString(R.string.connect_weapon_button),
                        getString(R.string.reconnect_weapon_button),
                        getString(R.string.connect_qr_weapon_button),
                        getString(R.string.second_gun_button)}, (dialog, which) -> {
                    if (which == 0) mConnectButton.performClick();
                    else if (which == 1) mReconnectButton.performClick();
                    else if (which == 2) mQRConnectButton.performClick();
                    else beginSecondGunScan();
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private void showLobbyTeams() {
        if (eventControlsRestricted()) return;
        if (!isTeamAssignmentScanAvailable())
            return;
        String[] teams = new String[getCurrentNetworkTeamCount()];
        for (int i = 0; i < teams.length; i++)
            teams[i] = getString(R.string.lobby_team_format, i + 1);
        new AlertDialog.Builder(this).setTitle(R.string.lobby_team_action)
                .setItems(teams, (dialog, which) -> assignTeamFromQrCode(
                        "SIMPLECOIL:RESPAWN:" + (which + 1)))
                .setNegativeButton(R.string.cancel, null).show();
    }

    private void showLobbyMatchOptions() {
        if (!canChangeGameModeInLobby())
            return;
        new AlertDialog.Builder(this).setTitle(R.string.lobby_match_options)
                .setItems(new String[]{getString(R.string.game_limit_button),
                        mPowerupSettingsButton.getText().toString(),
                        getString(R.string.lobby_range), getString(R.string.respawn_mode_title),
                        getString(R.string.grenade_damage_rule)}, (dialog, which) -> {
                    if (which == 0) requestGameLimit();
                    else if (which == 1) showPowerupSettingsMenu(findViewById(R.id.lobby_rules_button));
                    else if (which == 3) showRespawnModeMenu();
                    else if (which == 4) showGrenadeDamageMenu();
                    else {
                        PopupMenu popup = new PopupMenu(this, findViewById(R.id.lobby_rules_button));
                        popup.inflate(R.menu.firing_mode_menu);
                        popup.getMenu().findItem(R.id.firing_mode_outdoor_with_cone_item)
                                .setVisible(isLocalBoss());
                        popup.setOnMenuItemClickListener(this);
                        popup.show();
                    }
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private void showGrenadeDamageMenu() {
        if (!canChangeGameModeInLobby()) return;
        final int[] values = {1, 2, 3, 5, 10, 15};
        CharSequence[] choices = new CharSequence[values.length];
        int selected = 0;
        for (int i = 0; i < values.length; i++) {
            choices[i] = getString(R.string.grenade_damage_choice, values[i]);
            if (Globals.getInstance().mGrenadeDamage == -values[i]) selected = i;
        }
        new AlertDialog.Builder(this).setTitle(R.string.grenade_damage_rule)
                .setSingleChoiceItems(choices, selected, (dialog, which) -> {
                    if (canChangeGameModeInLobby()) {
                        Globals.getInstance().mGrenadeDamage = -values[which];
                        sharedPreferences.edit().putInt(PREF_GRENADE_DAMAGE, -values[which]).apply();
                        if (mIsServer && mTcpServer != null)
                            mTcpServer.sendAllGameInfo(TcpServer.SEND_ALL);
                        renderLobby();
                    }
                    dialog.dismiss();
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private void showLobbyAdvanced() {
        if (mMatchSession.active()) return;
        if (eventControlsRestricted()) {mEventKiosk.showOrganizerUnlock();return;}
        new AlertDialog.Builder(this).setTitle(R.string.lobby_more)
                .setItems(new String[]{getString(R.string.lobby_change_gun),
                        getString(R.string.lobby_manual_ip),
                        getString(mUseNetwork ? R.string.lobby_practice : R.string.lobby_auto_network),
                        getString(R.string.dedicated_server_button)}, (dialog, which) -> {
                    if (which == 0) showLobbyEquipment();
                    else if (which == 1) requestServerIP();
                    else if (which == 2) {
                        if (mUseNetwork) setLobbyPracticeMode();
                        else setLobbyNetworkMode(false);
                    } else {
                        leaveSharedLobby();
                        clearManualPhoneHost();
                        mDedicatedServerButton.performClick();
                    }
                }).setNegativeButton(R.string.cancel, null).show();
    }

    private void leaveSharedLobby() {
        leaveSharedLobby(true);
    }

    private void leaveSharedLobby(boolean notifyPeers) {
        mResumePeerHostSince = -1;
        if ((mIsServer || mPeerHostCreationPending) && mTcpServer != null) {
            if (notifyPeers) mTcpServer.cancelServer();
            else mTcpServer.stopTcpServer();
        }
        else if (mTcpClient != null) {
            if (notifyPeers) mTcpClient.leaveServer();
            mTcpClient.stopTcpClient();
        }
        if (mUDPListenerService != null) mUDPListenerService.stopListen();
        mReady = false;
        mIsServer = false;
        mLobbyJoined = false;
        mPeerHostCreationPending = false;
        mPeerUdpServerStarting = false;
        mLobbyTakeoverPending = false;
        mLobbyConnectionDeadline = 0;
        mLobbyTarget = null;
        // Do not forget another failed endpoint when this join also times out.
        // Otherwise two broken hosts can trap the phone in alternating retries.
        // A real network change clears the entire directory below.
        mSharedLobby.clearHosts();
        mLobbySearchStartedAt = SystemClock.elapsedRealtime();
        Globals.getInstance().mLobbyPlayerReady = Collections.emptyMap();
        Globals.getInstance().mLobbyPlayers = Collections.emptyMap();
        Globals.getInstance().mLobbyRoundActive = false;
    }

    private boolean retainingRelayLobby() {
        InetAddress host = Globals.getInstance().mServerIP;
        return !mIsServer && mTcpClient != null && mTcpClient.hasClientSession(host)
                && GameRelayService.configuredFor(host);
    }

    private boolean updateLobbyNetwork(String address, long now) {
        if (retainingRelayLobby() && mLobbyNetworkAddress != null) {
            // The admitted address stays stable across Wi-Fi and Bluetooth.
            // Losing the Wi-Fi network ID must not stop the reconnect worker.
            if (address == null) {
                mLobbyNetworkLostAt = now;
                mLobbyNotice = getString(R.string.lobby_reconnecting);
                return false;
            }
            if (address.split("/", 2)[0].equals(mLobbyNetworkAddress.split("/", 2)[0])) {
                if (mLobbyNetworkLostAt >= 0) mLobbyNotice = null;
                mLobbyNetworkLostAt = -1;
                mLobbyNetworkAddress = address;
                return true;
            }
        }
        // A short Wi-Fi drop is not a host cancellation or a new network.
        // Preserve the listener/session while the same hub comes back in range.
        if (address == null && mLobbyNetworkAddress != null) {
            if (mLobbyNetworkLostAt < 0) mLobbyNetworkLostAt = now;
            mLobbyNotice = getString(R.string.lobby_reconnecting);
            if (now - mLobbyNetworkLostAt < SharedLobby.EXPIRY_MS)
                return false;
        } else {
            if (mLobbyNetworkLostAt >= 0) mLobbyNotice = null;
            mLobbyNetworkLostAt = -1;
        }
        if (!android.text.TextUtils.equals(address, mLobbyNetworkAddress)) {
            if (mLobbyNetworkAddress != null) clearManualPhoneHost();
            if (mLobbyNetworkAddress != null)
                leaveSharedLobby(false);
            mSharedLobby.clear();
            mLobbyNetworkAddress = address;
            mLobbySearchStartedAt = now;
            mLobbyNextDiscoveryAt = 0;
        }
        return address != null;
    }

    private boolean hasCommittedRound() {
        // A start can be queued or in flight before its UI broadcast is handled.
        // Protect it too; another phone's countdown may already be running.
        return Globals.getInstance().mGameState != Globals.GAME_STATE_NONE
                || (mIsServer || mPeerHostCreationPending || mPeerUdpServerStarting)
                && mTcpServer != null && mTcpServer.hasPendingOrAnnouncedStart();
    }

    private void updateSharedLobby() {
        if (AdbUpdateReceiver.held()) return;
        Globals globals = Globals.getInstance();
        if (hasCommittedRound()) {
            // The UDP service can accept a same-round handoff while the screen
            // is paused. Recover that endpoint without opening a new lobby.
            if (mMatchSession.active() && globals.mRoundRoster != null && globals.mServerIP != null
                    && !allowsMatchHost(globals.mServerIP) && mUDPListenerService != null
                    && mMatchSession.handoff(globals.mServerIP.getHostAddress(), globals.mRoundRoster.token)) {
                mIsServer = mUDPListenerService.isPeerStateAuthority();
                saveMatchSession();
            }
            if (mMatchSession.active() && !mIsServer && mTcpClient != null
                    && !mTcpClient.hasClientSession() && networkServicesReady()
                    && isGameNetworkAvailable() && allowsMatchHost(globals.mServerIP))
                mTcpClient.startTcpClient();
            if (mUseNetwork && mIsServer && mTcpServer != null && !mTcpServer.isTcpServerReady()
                    && mUDPListenerService != null && mUDPListenerService.isPeerStateAuthority()) {
                mTcpServer.resumePeerRound(mSynchronizedRoundID, mSynchronizedStartAt,
                        mSynchronizedEndAt, mActivePeerRoundToken);
                if (mTcpClient != null) mTcpServer.restorePowerupAuthority(mTcpClient.powerupAuthoritySnapshot());
            }
            return;
        }
        boolean gunReady = mCommunicating && mCommandCharacteristic != null;
        if (globals.mLocalLobbyReady != gunReady) {
            globals.mLocalLobbyReady = gunReady;
            if (mReady && mIsServer && mTcpServer != null)
                mTcpServer.sendAllGameInfo(TcpServer.SEND_ALL);
            else if (mLobbyJoined && mTcpClient != null)
                mTcpClient.sendLobbyReady();
        }
        if (!mUseNetwork || !networkServicesReady())
            return;
        long now = SystemClock.elapsedRealtime();
        updateLobbyConnection(now);
        if (globals.mRequestedJoinTeam > 0 || mLobbyTakeoverPending) return;
        if (mReady && !mIsServer && !mLobbyJoined && !mLobbyTakeoverPending
                && mTcpClient.hasLobbyConnection()) {
            mLobbyJoined = true;
            mLobbyNotice = null;
            mTcpClient.sendLobbyReady();
            setTeam();
        }
        InetAddress local = isGameNetworkAvailable() ? Globals.getIPAddress(this) : null;
        String address = local == null ? null : local.getHostAddress();
        if (address != null && isWifiConnected()) {
            try {
                WifiManager manager = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                if (manager != null && manager.getConnectionInfo() != null)
                    address += "/" + manager.getConnectionInfo().getNetworkId();
            } catch (SecurityException ignored) { }
        }
        if (!updateLobbyNetwork(address, SystemClock.elapsedRealtime()))
            return;
        if (globals.mPlayerID <= 0) {
            globals.mPlayerID = 1;
            setTeam();
        }
        if (mMatchSession.active()) {
            // Discovery expiry, sitting out and a disconnected gun must never
            // turn a participant into a second game host.
            globals.mLobbyRoundActive = true;
            mLobbyNotice = getString(R.string.match_reconnecting);
            clearManualPhoneHost();
            if (!mReady && !mPeerHostCreationPending) {
                startGameInviteListening();
                joinNearbyLobby(new Intent().putExtra(UDPListenerService.INTENT_SERVERIP,
                        mMatchSession.host()));
            }
            return;
        }
        if (mIsServer && mTcpServer.isTcpServerReady() && mUDPListenerService.isHostingLobby())
            mSharedLobby.observe(new SharedLobby.Host(local, mUDPListenerService.lobbyHostKind(),
                    false, now, mUDPListenerService.hostAgeMillis()));
        if (!mReady && !mPeerHostCreationPending)
            startGameInviteListening();
        if (now >= mLobbyNextDiscoveryAt) {
            mUDPListenerService.discoverSharedLobby();
            mLobbyNextDiscoveryAt = now + 2_000;
        }
        SharedLobby.Host host = mSharedLobby.best(now);
        // A selected host or returning round host can resume ahead of auto
        // election, but never ahead of a live laptop or a newer manual choice.
        if ((mManualPhoneHost || mResumePeerHostSince >= 0) && !mReady
                && canCreatePhoneLobby(local, now)) {
            if (mPeerHostCreationPending && !mPeerUdpServerStarting) {
                mTcpServer.startTcpServer();
                startPeerUdpServerIfTcpReady();
            }
            createPeerLobbyIfNeeded();
            return;
        }
        if (host != null) {
            if (!host.address.equals(local) && !canCreatePhoneLobby(local, now)) {
                if (mManualPhoneHost) clearManualPhoneHost();
                mResumePeerHostSince = -1;
            }
            globals.mLobbyRoundActive = host.playing;
            mLobbySearchStartedAt = now;
            if (host.playing) {
                rememberMatch(host.address, null);
                if (!host.address.equals(globals.mServerIP) || !mLobbyJoined) {
                    // Do not leave a second idle lobby open alongside the match.
                    // Keep listening for its invites / next OPEN beacon.
                    if (mIsServer || mPeerHostCreationPending) {
                        if (mTcpServer != null && !mTcpServer.stopIdleLobbyForHandoff()) return;
                        leaveSharedLobby(false);
                        clearManualPhoneHost();
                        mSharedLobby.observe(host);
                        startGameInviteListening();
                    }
                    mLobbyNotice = getString(R.string.lobby_playing_elsewhere);
                }
                return;
            }
            if (globals.mWaitingForLobbyRoundEnd) {
                clearRoundSitOut();
                mLobbyNotice = null;
                if (mReady && !mIsServer) {
                    joinLobbyTakeover(new Intent().putExtra(UDPListenerService.INTENT_SERVERIP,
                            host.address.getHostAddress()));
                    return;
                }
            }
            if (mLobbyTakeoverPending || (mReady && host.address.equals(globals.mServerIP)))
                return;
            if (!mReady && !mPeerHostCreationPending) {
                joinNearbyLobby(new Intent().putExtra(UDPListenerService.INTENT_SERVERIP,
                        host.address.getHostAddress()));
            } else if (!host.address.equals(local)) {
                mReady = true;
                joinLobbyTakeover(new Intent().putExtra(UDPListenerService.INTENT_SERVERIP,
                        host.address.getHostAddress()));
            }
            return;
        }
        globals.mLobbyRoundActive = false;
        if (!mReady && !mPeerHostCreationPending && now - mLobbySearchStartedAt
                >= SharedLobby.DISCOVERY_MS + (local.getAddress()[3] & 255) * 8L)
            createPeerLobbyIfNeeded();
    }

    private void updateLobbyConnection(long now) {
        Globals globals = Globals.getInstance();
        if (hasCommittedRound()) return;
        SharedLobby.Host connectedHost = mTcpClient.lobbyHost(now);
        if (!mIsServer && connectedHost != null
                && (mLobbyTarget == null || mLobbyTarget.equals(connectedHost.address))) {
            mSharedLobby.observe(connectedHost);
            mLobbyConnectionDeadline = connectedHost.seenAt + SharedLobby.CONNECTION_TIMEOUT_MS;
        }
        if (mIsServer && mTcpServer.isTcpServerReady() && mUDPListenerService.isHostingLobby())
            mLobbyConnectionDeadline = now + SharedLobby.CONNECTION_TIMEOUT_MS;
        // An admitted relay can take longer than discovery's initial join
        // deadline. Its TCP worker remains bound to this host until an explicit
        // leave, cancellation, or host takeover retires the session.
        if (retainingRelayLobby()) return;
        if (mReady || mPeerHostCreationPending || mLobbyTakeoverPending) {
            if (mLobbyConnectionDeadline == 0)
                mLobbyConnectionDeadline = now + SharedLobby.CONNECTION_TIMEOUT_MS;
            if (now >= mLobbyConnectionDeadline) {
                if ((mIsServer || mPeerHostCreationPending || mPeerUdpServerStarting)
                        && mTcpServer != null && !mTcpServer.stopIdleLobbyForHandoff()) return;
                InetAddress failed = mLobbyTarget != null ? mLobbyTarget : globals.mServerIP;
                leaveSharedLobby(false);
                mSharedLobby.failed(failed, now);
                clearManualPhoneHost();
                globals.mRequestedJoinTeam = 0;
                clearRoundSitOut();
                mLobbyNotice = getString(R.string.lobby_host_timeout);
                startGameInviteListening();
            }
        }
    }

    private boolean canCreatePhoneLobby(InetAddress local, long now) {
        if (mMatchSession.active() || hasCommittedRound()
                || Globals.getInstance().mWaitingForLobbyRoundEnd
                || eventControlsRestricted() || !mPhoneHostingEnabled || local == null
                || mSharedLobby.isBackedOff(local, now)) return false;
        SharedLobby.Host host = mSharedLobby.best(now);
        if (host == null || host.address.equals(local)) return true;
        if (host.playing || host.kind == SharedLobby.Kind.LAPTOP) return false;
        if (!mManualPhoneHost) return false;
        return SharedLobby.preferred(new SharedLobby.Host(local, SharedLobby.Kind.MANUAL_PHONE,
                false, now, Math.max(0, now - mManualHostSelectedAt)), host);
    }

    private void clearManualPhoneHost() {
        mManualPhoneHost = false;
        mManualHostSelectedAt = -1;
        if (mUDPListenerService != null) mUDPListenerService.setManualPhoneHost(false, -1);
        if (mTcpServer != null) mTcpServer.setLobbyHostRole(false,
                mUDPListenerService == null ? -1 : mUDPListenerService.hostStartedAt());
    }

    private void setPhoneHostingEnabled(boolean enabled) {
        mPhoneHostingEnabled = enabled;
        sharedPreferences.edit().putBoolean(PREF_PHONE_HOSTING_ENABLED, enabled).apply();
    }

    private void showStopHostingDialog() {
        if (!mUseNetwork || !mIsServer || hasCommittedRound()
                || mStopHostingDialog != null && mStopHostingDialog.isShowing()) return;
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.lobby_stop_hosting_title)
                .setMessage(R.string.lobby_stop_hosting_message)
                .setPositiveButton(R.string.lobby_stop_hosting, (ignored, which) -> stopPhoneHosting())
                .setNegativeButton(R.string.lobby_keep_hosting, null)
                .create();
        mStopHostingDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (mStopHostingDialog == dialog) mStopHostingDialog = null;
        });
        dialog.show();
    }

    private void dismissStopHostingDialog() {
        AlertDialog dialog = mStopHostingDialog;
        mStopHostingDialog = null;
        if (dialog != null) dialog.dismiss();
    }

    private void stopPhoneHosting() {
        if (!mUseNetwork || !mIsServer || hasCommittedRound()) return;
        // A client can request a start while the confirmation is open. Retire
        // only an idle lobby, atomically with the server's start decision.
        if (mTcpServer != null && !mTcpServer.cancelIdleLobby()) return;
        setPhoneHostingEnabled(false);
        leaveSharedLobby();
        clearManualPhoneHost();
        mLobbyNotice = getString(R.string.lobby_waiting_for_host);
        startGameInviteListening();
        renderLobby();
    }

    private void recordLobbyConnectionFailure() {
        if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) return;
        InetAddress failed = mLobbyTarget != null ? mLobbyTarget : Globals.getInstance().mServerIP;
        mSharedLobby.failed(failed, SystemClock.elapsedRealtime());
        mLobbyTarget = null;
        mLobbyConnectionDeadline = 0;
        mResumePeerHostSince = -1;
        mLobbyJoined = false;
        clearManualPhoneHost();
    }

    /** A queued UDP discovery failure cannot retire a newer, working TCP lobby. */
    private boolean shouldIgnoreStaleDiscoveryFailure(Intent failure, boolean tcpTerminal) {
        String action = failure.getAction();
        if (tcpTerminal || !(NetMsg.NETMSG_FAILEDTOJOIN.equals(action)
                || NetMsg.NETMSG_SERVERUNREACHABLE.equals(action))
                || !mUseNetwork || !mReady || mIsServer || mLobbyTakeoverPending || mTcpClient == null)
            return false;
        InetAddress host = Globals.getInstance().mServerIP;
        if (host == null || mLobbyTarget != null && !mLobbyTarget.equals(host)
                || !mTcpClient.hasClientSession(host))
            return false;
        String failedAddress = failure.getStringExtra(UDPListenerService.INTENT_SERVERIP);
        if (failedAddress != null && !host.getHostAddress().equals(failedAddress))
            return false;
        SharedLobby.Host connected = mTcpClient.lobbyHost(SystemClock.elapsedRealtime());
        return connected != null && host.equals(connected.address);
    }

    private void toggleManualPhoneHost() {
        Globals globals = Globals.getInstance();
        if (!mUseNetwork || !networkServicesReady() || !isGameNetworkAvailable()
                || hasCommittedRound() || mMatchSession.active()) return;
        long now = SystemClock.elapsedRealtime();
        mSharedLobby.observe(mTcpClient.lobbyHost(now));
        if (mSharedLobby.laptop(now) != null) {
            Toast.makeText(this, R.string.lobby_laptop_priority, Toast.LENGTH_LONG).show();
            return;
        }
        SharedLobby.Host current = mSharedLobby.best(now);
        if (globals.mLobbyRoundActive || current != null && current.playing) {
            Toast.makeText(this, R.string.lobby_playing_elsewhere, Toast.LENGTH_LONG).show();
            return;
        }
        if (mManualPhoneHost) {
            clearManualPhoneHost();
            if (mIsServer) mTcpServer.sendAllGameInfo(TcpServer.SEND_ALL);
        } else {
            // Selection is a new claim. Within a simultaneous-claim window all
            // devices use the same IP tie-break rather than trading host forever.
            if (!mIsServer) leaveSharedLobby(true);
            setPhoneHostingEnabled(true);
            mManualPhoneHost = true;
            mManualHostSelectedAt = now;
            mUDPListenerService.setManualPhoneHost(true, now);
            mTcpServer.setLobbyHostRole(true, now);
            if (mIsServer) mTcpServer.sendAllGameInfo(TcpServer.SEND_ALL);
            else createPeerLobbyIfNeeded();
        }
        renderLobby();
    }

    private void lobbyText(int id, CharSequence value) {
        TextView view = findViewById(id);
        if (!android.text.TextUtils.equals(view.getText(), value))
            view.setText(value);
    }

    private void updateLobbyContentInset() {
        View dock = findViewById(R.id.lobby_action_bar);
        View scroll = findViewById(R.id.scrollView);
        int inset = dock.getVisibility() == View.VISIBLE ? dock.getHeight() : 0;
        if (scroll.getPaddingBottom() != inset)
            scroll.setPadding(scroll.getPaddingLeft(), scroll.getPaddingTop(),
                    scroll.getPaddingRight(), inset);
    }

    private void renderLobby() {
        syncEventControls();
        View panel = findViewById(R.id.lobby_panel);
        if (panel == null || mGameModeTV == null)
            return;
        Globals globals = Globals.getInstance();
        boolean inGame = globals.mGameState != Globals.GAME_STATE_NONE;
        lobbyText(R.id.lobby_title, globals.mEventTitle);
        boolean showRebalance = mUseNetwork && mIsServer && globals.mBalancedRandom
                && globals.mGameMode == Globals.GAME_MODE_2TEAMS && !inGame;
        findViewById(R.id.lobby_rebalance_button).setVisibility(showRebalance ? View.VISIBLE : View.GONE);
        findViewById(R.id.lobby_rebalance_button).setEnabled(canRebalanceTeamsInLobby());
        findViewById(R.id.lobby_rebalance_hint).setVisibility(showRebalance ? View.VISIBLE : View.GONE);
        if (!mIsServer || hasCommittedRound()) dismissStopHostingDialog();
        findViewById(R.id.game_host_badge).setVisibility(inGame && mIsServer ? View.VISIBLE : View.GONE);
        findViewById(R.id.lobby_host_banner).setVisibility(mIsServer ? View.VISIBLE : View.GONE);
        lobbyText(R.id.lobby_host_banner, getString(mManualPhoneHost
                ? R.string.lobby_you_manual_host : R.string.lobby_you_host));
        panel.setVisibility(inGame ? View.GONE : View.VISIBLE);
        findViewById(R.id.lobby_action_bar).setVisibility(inGame ? View.GONE : View.VISIBLE);
        updateLobbyContentInset();
        findViewById(R.id.connect_layout).setVisibility(View.GONE);
        findViewById(R.id.play_layout).setVisibility(inGame ? View.VISIBLE : View.GONE);
        findViewById(R.id.map_fragment).setVisibility(inGame ? View.VISIBLE : View.GONE);
        updateGrenadePairingDisplay();
        updateGpsCoordinatesDisplay();
        if (inGame)
            return;
        renderLastGameStats();
        boolean wifi = isGameNetworkAvailable();
        String wifiName = getString(R.string.lobby_wifi_needed);
        if (wifi) {
            wifiName = getString(R.string.lobby_wifi_connected);
            WifiManager manager = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            try {
                if (manager != null && manager.getConnectionInfo() != null) {
                    String ssid = manager.getConnectionInfo().getSSID();
                    if (ssid != null && !"<unknown ssid>".equals(ssid))
                        wifiName = ssid.replace("\"", "");
                }
            } catch (SecurityException ignored) { }
        }
        lobbyText(R.id.lobby_connection_title, getString(mUseNetwork
                ? R.string.lobby_connection_label : R.string.lobby_practice_label));
        lobbyText(R.id.lobby_wifi, mUseNetwork ? wifiName : getString(R.string.lobby_practice));
        lobbyText(R.id.lobby_wifi_button, getString(mUseNetwork
                ? R.string.lobby_wifi_action : R.string.lobby_change_mode));
        long now = SystemClock.elapsedRealtime();
        SharedLobby.Host selected = mSharedLobby.get(globals.mServerIP, now);
        boolean laptop = mSharedLobby.laptop(now) != null;
        lobbyText(R.id.lobby_host, !mUseNetwork ? getString(R.string.lobby_practice_hint)
                : mIsServer ? getString(mManualPhoneHost
                ? R.string.lobby_you_manual_host : R.string.lobby_you_host)
                : mLobbyJoined && globals.mServerIP != null ? getString(R.string.lobby_other_host,
                globals.mServerIP.getHostAddress()) + (selected != null && selected.kind.priority > 0
                ? getString(selected.kind == SharedLobby.Kind.LAPTOP ? R.string.lobby_laptop_host_suffix
                : R.string.lobby_manual_host_suffix) : "") : getString(mPhoneHostingEnabled
                ? R.string.lobby_same_wifi : R.string.lobby_waiting_for_host));
        lobbyText(R.id.lobby_host_button, getString(laptop ? R.string.lobby_laptop_controls_host
                : mManualPhoneHost ? R.string.lobby_host_auto : R.string.lobby_host_manual));
        findViewById(R.id.lobby_host_button).setVisibility(mUseNetwork ? View.VISIBLE : View.GONE);
        findViewById(R.id.lobby_host_button).setEnabled(mUseNetwork && wifi && !laptop
                && !globals.mLobbyRoundActive && !hasCommittedRound() && networkServicesReady());
        lobbyText(R.id.lobby_status, !mUseNetwork ? getString(R.string.lobby_practice)
                : mLobbyNotice != null ? mLobbyNotice : mLobbyJoined
                ? getString(R.string.lobby_connected) : getString(mReady || mPeerHostCreationPending
                ? R.string.lobby_joining : mPhoneHostingEnabled
                ? R.string.lobby_searching : R.string.lobby_waiting_for_host));
        lobbyText(R.id.lobby_relay_status, mUseNetwork ? GameRelayService.status(this) : "");
        lobbyText(R.id.lobby_name, globals.mPlayerName);
        lobbyText(R.id.lobby_gun_status, lobbyGunStatus());
        updateBatteryDisplay();
        lobbyText(R.id.lobby_team, lobbyTeamLabel(globals.mPlayerID));
        lobbyText(R.id.lobby_gun_button, getString(mCommunicating ? R.string.lobby_change_gun
                : isLobbyPairingBusy() ? R.string.cancel : R.string.lobby_gun_action));
        lobbyText(R.id.lobby_team_button, lobbyTeamLabel(globals.mPlayerID));
        findViewById(R.id.lobby_team_button).setEnabled(isTeamAssignmentScanAvailable()
                && !globals.mLobbyRoundActive && !globals.mWaitingForLobbyRoundEnd);
        findViewById(R.id.lobby_scan_button).setEnabled(isTeamAssignmentScanAvailable());
        lobbyText(R.id.lobby_mode_button, lobbyGameModeLabel());
        findViewById(R.id.lobby_mode_button).setEnabled(canChangeGameModeInLobby());
        findViewById(R.id.lobby_rules_button).setVisibility(canChangeGameModeInLobby() ? View.VISIBLE : View.GONE);
        lobbyText(R.id.lobby_rules, lobbyMatchSummary());
        Map<Byte, LobbyPlayer> players = new TreeMap<>();
        if (mLobbyJoined)
            players.putAll(mIsServer && mTcpServer != null
                    ? mTcpServer.getLobbyPlayersSnapshot() : globals.mLobbyPlayers);
        boolean localClockReady = !mUseNetwork || mIsServer
                || mTcpClient != null && mTcpClient.isClockSynchronized();
        players.put(globals.mPlayerID, new LobbyPlayer(globals.mPlayerID, globals.mPlayerName,
                !mUseNetwork || mLobbyJoined, mCommunicating && mCommandCharacteristic != null,
                localClockReady, mUseNetwork && globals.mLocalLobbyBenched && !mIsServer, mIsServer));
        int readyCount = 0, activeCount = 0;
        StringBuilder blockers = new StringBuilder();
        StringBuilder roster = new StringBuilder().append(mIsServer).append(globals.mGameMode)
                .append(globals.mBossMode).append(globals.mInfectionMode).append(globals.mLobbyRoundActive);
        for (LobbyPlayer player : players.values()) {
            if (!player.benched) {
                activeCount++;
                if (player.ready()) readyCount++;
                else if (player.id != globals.mPlayerID) {
                    if (blockers.length() > 0) blockers.append(", ");
                    blockers.append(lobbyPlayerName(player)).append(": ").append(lobbyPlayerStatus(player));
                }
            }
            roster.append('|').append(player.id).append(':').append(player.name).append(':')
                    .append(player.status()).append(':').append(player.host).append(':')
                    .append(globals.calcNetworkTeam(player.id));
        }
        String signature = roster.toString();
        if (!signature.equals(mLobbyRosterSignature)) {
            mLobbyRosterSignature = signature;
            LinearLayout container = findViewById(R.id.lobby_roster);
            container.removeAllViews();
            renderLobbyRoster(container, players);
        }
        lobbyText(R.id.lobby_roster_title, getString(R.string.lobby_roster_count, readyCount, activeCount)
                + (players.size() > activeCount ? getString(R.string.lobby_bench_count,
                players.size() - activeCount) : ""));
        lobbyText(R.id.lobby_blockers, blockers.toString());
        findViewById(R.id.lobby_blockers).setVisibility(mIsServer && blockers.length() > 0
                ? View.VISIBLE : View.GONE);
        int label;
        int hint;
        boolean enabled = false;
        if (mUseNetwork && (globals.mLobbyRoundActive || globals.mWaitingForLobbyRoundEnd)) {
            label = mCommunicating ? R.string.lobby_join_by_qr : R.string.lobby_gun_action;
            hint = R.string.lobby_join_by_qr_hint;
            enabled = !mLobbyTakeoverPending && globals.mRequestedJoinTeam == 0;
        } else if (mUseNetwork && globals.mLocalLobbyBenched && !mIsServer) {
            label = R.string.lobby_benched; hint = R.string.lobby_bench_hint;
        } else if (!mCommunicating) {
            label = isLobbyPairingBusy() ? R.string.cancel : R.string.lobby_gun_action;
            hint = R.string.lobby_gun_missing;
            enabled = true;
        } else if (mUseNetwork && !wifi) {
            label = R.string.lobby_wifi_needed; hint = R.string.lobby_same_wifi; enabled = true;
        } else if (!mUseNetwork) {
            label = R.string.lobby_start; hint = R.string.lobby_practice; enabled = true;
        } else if (!mLobbyJoined) {
            label = R.string.lobby_joining; hint = R.string.lobby_same_wifi;
        } else if (!mIsServer) {
            label = R.string.lobby_wait_host; hint = R.string.lobby_host_starts;
        } else if (activeCount < 2) {
            label = R.string.lobby_wait_players; hint = R.string.lobby_invite_players;
        } else if (readyCount < activeCount) {
            label = R.string.lobby_wait_ready; hint = R.string.lobby_check_roster;
        } else if ((globals.mBossMode || globals.mInfectionMode)
                && (!players.containsKey((byte) 1) || players.get((byte) 1).benched)) {
            label = R.string.lobby_need_leader; hint = R.string.lobby_choose_leader;
        } else if (mTcpServer == null || !mTcpServer.arePlayerClocksSynchronized()) {
            label = R.string.lobby_syncing; hint = R.string.lobby_host_starts;
        } else {
            label = R.string.lobby_start; hint = R.string.lobby_all_ready; enabled = true;
        }
        lobbyText(R.id.lobby_primary_button, getString(label));
        findViewById(R.id.lobby_primary_button).setEnabled(enabled);
        lobbyText(R.id.lobby_next_step, getString(hint));
        if (!mCommunicating && !globals.mLocalLobbyBenched && !globals.mLobbyRoundActive)
            lobbyText(R.id.lobby_next_step, lobbyGunStatus());
        boolean restricted = eventControlsRestricted();
        findViewById(R.id.lobby_event_button).setVisibility(globals.mEventMode ? View.VISIBLE : View.GONE);
        for (int id : new int[]{R.id.lobby_name_button, R.id.lobby_wifi_button, R.id.lobby_more_button})
            findViewById(id).setEnabled(!restricted);
        if (restricted) {
            applyRestrictedLobbyControls();
            lobbyText(R.id.lobby_next_step, getString(isEventModeLateTeamQrJoinAvailable()
                    ? R.string.lobby_join_by_qr_hint : R.string.event_controlled));
        }
        if (mMatchSession.active()) {
            findViewById(R.id.lobby_host_button).setEnabled(false);
            findViewById(R.id.lobby_more_button).setEnabled(false);
            if (label == R.string.lobby_start) findViewById(R.id.lobby_primary_button).setEnabled(false);
            lobbyText(R.id.lobby_next_step, getString(R.string.match_reconnecting));
        }
    }

    private void applyRestrictedLobbyControls() {
        for (int id : new int[]{R.id.lobby_team_button, R.id.lobby_mode_button,
                R.id.lobby_rules_button, R.id.lobby_host_button}) findViewById(id).setEnabled(false);
        boolean lateJoin = isEventModeLateTeamQrJoinAvailable();
        findViewById(R.id.lobby_scan_button).setEnabled(lateJoin);
        // A disconnected gun retains its pairing action. A connected gun may
        // only use the host-validated team QR join, never start a local round.
        if (mCommunicating) findViewById(R.id.lobby_primary_button).setEnabled(lateJoin);
    }

    private String lobbyGameModeLabel() {
        Globals globals = Globals.getInstance();
        if (globals.mBalancedRandom)
            return getString(globals.mBalancedRequireQr ? R.string.game_mode_balanced_qr
                    : R.string.game_mode_balanced_no_qr);
        return getString(globals.mInfectionMode ? R.string.game_mode_infection
                : globals.mCaptureTheFlag ? R.string.game_mode_ctf : globals.mBossMode ? R.string.game_mode_boss
                : globals.mTournamentMode ? R.string.game_mode_tournament_2teams
                : globals.mGameMode == 4 ? R.string.game_mode_4teams
                : globals.mGameMode == 2 ? R.string.game_mode_2teams : R.string.game_mode_ffa);
    }

    private void renderLastGameStats() {
        if (!mLastGameStatsLoaded) {
            mLastGameStats = LastGameStats.load(getSharedPreferences(PREF_NAME, MODE_PRIVATE));
            mLastGameStatsLoaded = true;
        }
        findViewById(R.id.lobby_last_game).setVisibility(mLastGameStats == null ? View.GONE : View.VISIBLE);
        if (mLastGameStats == null) return;
        LastGameStats stats = mLastGameStats;
        lobbyText(R.id.lobby_last_game_title, getString(stats.leftEarly
                ? R.string.lobby_previous_game_left : R.string.lobby_previous_game));
        lobbyText(R.id.lobby_last_game_mode, stats.mode + (stats.team.isEmpty() ? "" : " / " + stats.team));
        lobbyStat(R.id.lobby_last_game_kills, R.string.lobby_stat_kills, stats.kills);
        lobbyStat(R.id.lobby_last_game_deaths, R.string.lobby_stat_deaths, stats.deaths);
        lobbyStat(R.id.lobby_last_game_hits, R.string.lobby_stat_hits, stats.hitsTaken);
        findViewById(R.id.lobby_last_game_team).setVisibility(stats.teamKills < 0 ? View.GONE : View.VISIBLE);
        lobbyText(R.id.lobby_last_game_team, getString(stats.captures
                        ? R.string.lobby_stat_team_captures : R.string.lobby_stat_team_kills,
                Math.max(0, stats.teamKills)));
        findViewById(R.id.lobby_last_game_analytics).setVisibility(
                stats.analyticsAvailable ? View.VISIBLE : View.GONE);
        if (stats.analyticsAvailable) {
            Double accuracy = stats.analyticsComplete
                    ? RoundStatistics.accuracyPercent(stats.shots, stats.confirmedHits) : null;
            lobbyText(R.id.lobby_last_game_accuracy, accuracy == null
                    ? getString(R.string.lobby_stat_accuracy_unavailable)
                    : getString(R.string.lobby_stat_accuracy, accuracy));
            lobbyText(R.id.lobby_last_game_shots, getString(stats.analyticsComplete
                    ? R.string.lobby_stat_gun_hits : R.string.lobby_stat_local_confirmations,
                    stats.confirmedHits, stats.shots));
            lobbyText(R.id.lobby_last_game_streaks, getString(R.string.lobby_stat_streaks,
                    stats.bestKillStreak, stats.bestDeathStreak));
            lobbyText(R.id.lobby_last_game_skill, getString(R.string.lobby_stat_skill,
                    stats.skillBefore, stats.skillAfter, stats.skillAfter - stats.skillBefore));
            lobbyText(R.id.lobby_last_game_analytics_note, getString(stats.analyticsComplete
                    ? R.string.lobby_stat_analytics_note : R.string.lobby_stat_analytics_limited));
        }
    }

    private void lobbyStat(int view, int label, int count) {
        SpannableString text = new SpannableString(getString(label, count));
        int newline = text.toString().indexOf('\n');
        if (newline > 0)
            text.setSpan(new RelativeSizeSpan(1.7f), 0, newline, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        lobbyText(view, text);
    }

    private String lobbyPlayerName(LobbyPlayer player) {
        String name = player.name.trim();
        return name.isEmpty() || "Player".equalsIgnoreCase(name)
                ? getString(R.string.lobby_default_name, (int) player.id) : name;
    }

    private String lobbyPlayerStatus(LobbyPlayer player) {
        switch (player.status()) {
            case BENCHED: return getString(R.string.lobby_benched);
            case RECONNECTING: return getString(R.string.lobby_reconnecting);
            case NEEDS_GUN: return getString(R.string.lobby_not_ready);
            case SYNCING: return getString(R.string.lobby_syncing_short);
            default: return getString(R.string.lobby_ready);
        }
    }

    private int lobbyDp(int dp) { return Math.round(dp * getResources().getDisplayMetrics().density); }

    private void renderLobbyRoster(LinearLayout container, Map<Byte, LobbyPlayer> players) {
        Map<Integer, List<LobbyPlayer>> groups = new TreeMap<>();
        for (LobbyPlayer player : players.values()) {
            int group = player.benched ? 5 : Globals.getInstance().mGameMode == Globals.GAME_MODE_FFA
                    ? 0 : Globals.getInstance().calcNetworkTeam(player.id);
            if (!groups.containsKey(group)) groups.put(group, new ArrayList<>());
            groups.get(group).add(player);
        }
        int[] colors = {0xFFDDE8F5, 0xFFFF9B91, 0xFF91C9FF, 0xFFBCE698, 0xFFD6B0FF, 0xFF9FB1C7};
        for (Map.Entry<Integer, List<LobbyPlayer>> group : groups.entrySet()) {
            int team = group.getKey();
            TextView heading = new TextView(this);
            heading.setText((team == 5 ? getString(R.string.lobby_benched)
                    : lobbyTeamLabel(group.getValue().get(0).id)) + " / " + group.getValue().size());
            heading.setTextSize(22);
            heading.setTypeface(null, android.graphics.Typeface.BOLD);
            heading.setTextColor(colors[Math.max(0, Math.min(5, team))]);
            heading.setPadding(0, lobbyDp(8), 0, lobbyDp(2));
            container.addView(heading);
            for (LobbyPlayer player : group.getValue()) {
                LinearLayout row = new LinearLayout(this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(lobbyDp(48));
                TextView name = new TextView(this);
                String title = lobbyPlayerName(player)
                        + (player.id == Globals.getInstance().mPlayerID ? " " + getString(R.string.lobby_you).trim() : "")
                        + (player.host ? " / " + getString(R.string.lobby_host_badge) : "");
                name.setText(title + "\n" + lobbyPlayerStatus(player));
                name.setTextSize(14);
                name.setTextColor(player.ready() ? 0xFFBCE698 : 0xFFDDE8F5);
                row.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
                if (mIsServer && player.id != Globals.getInstance().mPlayerID
                        && !Globals.getInstance().mLobbyRoundActive) {
                    Button bench = new Button(this, null, android.R.attr.borderlessButtonStyle);
                    bench.setText(player.benched ? R.string.lobby_play : R.string.lobby_bench);
                    bench.setTextColor(0xFFFFBA6A);
                    bench.setTextSize(13);
                    bench.setAllCaps(false);
                    bench.setMinWidth(lobbyDp(64));
                    bench.setMinimumHeight(lobbyDp(48));
                    bench.setContentDescription(getString(player.benched
                            ? R.string.lobby_play_named : R.string.lobby_bench_named, lobbyPlayerName(player)));
                    bench.setOnClickListener(v -> {
                        if (mIsServer && mTcpServer != null
                                && Globals.getInstance().mGameState == Globals.GAME_STATE_NONE) {
                            bench.setEnabled(false);
                            mTcpServer.setLobbyPlayerBenched(player.id, !player.benched);
                            mLobbyRosterSignature = null;
                        }
                    });
                    row.addView(bench);
                }
                container.addView(row);
            }
        }
    }

    private String lobbyMatchSummary() {
        Globals g = Globals.getInstance();
        String duration = (g.mGameLimit & Globals.GAME_LIMIT_TIME) != 0
                ? getString(R.string.lobby_minutes, g.mTimeLimit) : getString(R.string.lobby_no_timer);
        String limits = duration;
        if ((g.mGameLimit & Globals.GAME_LIMIT_LIVES) != 0)
            limits += " / " + getString(R.string.lobby_lives, g.mLivesLimit);
        if ((g.mGameLimit & Globals.GAME_LIMIT_SCORE) != 0)
            limits += " / " + getString(g.mCaptureTheFlag ? R.string.lobby_capture_target
                    : R.string.lobby_kill_target, g.mScoreLimit);
        String fire = isLocalBoss() ? getString(R.string.lobby_boss_fire)
                : g.mTournamentMode ? getString(R.string.shot_mode_single)
                : getString(R.string.lobby_selectable_fire);
        long reload = g.mInfectionMode && g.mPlayerID == 1 ? g.mReloadTime / 5 : g.mReloadTime;
        String weapon = getString(R.string.lobby_weapon_summary, fire,
                String.format(java.util.Locale.getDefault(), "%.1f", reload / 1000.0),
                getString(isDualGunMode() && (gunPowerMode(false).isLowPower()
                        || gunPowerMode(true).isLowPower()) ? R.string.recoil_per_gun_low_power
                        : gunPowerMode(false).isLowPower() ? R.string.recoil_low_power_summary
                        : gunPowerMode(false).recoilEnabled(mRecoilEnabled, g.mTournamentMode)
                        ? R.string.recoil_enabled : R.string.recoil_disabled));
        String objective = getString(g.mInfectionMode ? R.string.lobby_goal_infection
                : g.mCaptureTheFlag ? R.string.lobby_goal_ctf
                : g.mBossMode ? R.string.lobby_goal_boss : R.string.lobby_goal_kills);
        long respawnSeconds = Globals.respawnWaitSeconds(mUseNetwork, false, g.mGameMode,
                g.mRespawnTime, g.mHostCustomRules, g.mRespawnQrEnabled);
        boolean teamCheckpoints = mUseNetwork && g.mGameMode != Globals.GAME_MODE_FFA && g.mRespawnQrEnabled;
        String respawn = getString(teamCheckpoints ? R.string.respawn_summary_qr
                : R.string.respawn_summary_timer, respawnSeconds / 60, respawnSeconds % 60);
        return limits + "\n" + getString(R.string.lobby_vitals_summary, g.mFullHealth,
                g.mFullShields, g.mFullReload & 255) + "\n"
                + getString(R.string.grenade_damage_summary, -g.mGrenadeDamage)
                + "\n" + weapon + "\n" + respawn + "\n" + objective;
    }

    private String lobbyTeamLabel(byte playerID) {
        Globals globals = Globals.getInstance();
        if (globals.mGameMode == Globals.GAME_MODE_FFA)
            return getString(R.string.lobby_no_teams);
        if (globals.mBossMode)
            return getString(playerID == Globals.BOSS_PLAYER_ID ? R.string.lobby_role_boss : R.string.lobby_role_hunters);
        if (globals.mInfectionMode)
            return getString(playerID == 1 ? R.string.lobby_role_zombie : R.string.lobby_role_survivors);
        return getString(R.string.lobby_team_format, globals.calcNetworkTeam(playerID));
    }

    private void startPeerUdpServerIfTcpReady() {
        if (mMatchSession.active()) {
            if (!mIsServer && (mPeerHostCreationPending || mPeerUdpServerStarting)) {
                if (mTcpServer != null) mTcpServer.stopTcpServer();
                if (mPeerUdpServerStarting && mUDPListenerService != null) mUDPListenerService.cancelServer();
                mPeerHostCreationPending = mPeerUdpServerStarting = false;
                mReady = false;
            }
            return;
        }
        if (!mPeerHostCreationPending || mPeerUdpServerStarting || mTcpServer == null
                || mUDPListenerService == null || !mTcpServer.isTcpServerReady())
            return;
        mPeerUdpServerStarting = true;
        mUDPListenerService.setManualPhoneHost(mManualPhoneHost, mManualHostSelectedAt);
        mUDPListenerService.resumeHostTenure(mManualPhoneHost ? mManualHostSelectedAt : mResumePeerHostSince);
        mUDPListenerService.createServer();
    }

    /** Start a peer lobby once; TCP must be ready before UDP advertises it. */
    private void createPeerLobbyIfNeeded() {
        if (!networkServicesReady()) {
            Log.w(TAG, "Ignoring lobby creation before network services are ready");
            return;
        }
        if (mReady || mPeerHostCreationPending || mPeerUdpServerStarting)
            return;
        long now = SystemClock.elapsedRealtime();
        InetAddress local = Globals.getIPAddress(this);
        mSharedLobby.observe(mTcpClient.lobbyHost(now));
        if (!canCreatePhoneLobby(local, now)) return;
        mPeerHostCreationPending = true;
        mLobbyTarget = local;
        mLobbyConnectionDeadline = now + SharedLobby.CONNECTION_TIMEOUT_MS;
        mTcpServer.setLobbyHostRole(mManualPhoneHost, mManualPhoneHost ? mManualHostSelectedAt : mResumePeerHostSince);
        mTcpServer.setDedicated(false);
        Globals.getInstance().mLocalLobbyBenched = false;
        Globals.getInstance().mWaitingForLobbyRoundEnd = false;
        Globals.getInstance().mSittingOutRoundToken = null;
        Globals.getInstance().mLobbyRoundActive = false;
        mPeerUdpServerStarting = false;
        mTcpServer.startTcpServer();
        startPeerUdpServerIfTcpReady();
        setNetworkMenu(NETWORK_TYPE_JOINING);
    }

    private void setupTcpClientServiceConnection() {
        if (mTcpClientServiceBound) return;
        mTcpClientServiceConnection = createTcpClientServiceConnection();
        Intent serviceIntent = new Intent(getBaseContext(), TcpClient.class);
        startService(serviceIntent);
        mTcpClientServiceBound = bindService(serviceIntent, mTcpClientServiceConnection, BIND_AUTO_CREATE);
        if (!mTcpClientServiceBound)
            mTcpClientServiceConnection = null;
    }

    private ServiceConnection createTcpClientServiceConnection() {
        return new ServiceConnection() {

            @Override
            public void onServiceConnected(ComponentName componentName, IBinder service) {
                if (mTcpClientServiceConnection != this || !mTcpClientServiceBound
                        || isFinishing() || isDestroyed())
                    return;
                mTcpClient = ((TcpClient.LocalBinder) service).getService();
                consumePendingServerEvent();
                if (mAppUpdates != null) mAppUpdates.onSourceChanged();
            }

            @Override
            public void onServiceDisconnected(ComponentName componentName) {
                if (mTcpClientServiceConnection != this || !mTcpClientServiceBound
                        || isFinishing() || isDestroyed())
                    return;
                mTcpClient = null;
                if (mAppUpdates != null) mAppUpdates.onSourceChanged();
            }
        };
    }

    private void consumePendingServerEvent() {
        if (!mNetworkReceiverRegistered)
            return;
        if (mTcpClient != null) {
            Intent event = mTcpClient.consumePendingTerminalEvent();
            if (event != null) {
                mUDPUpdateReceiver.onReceive(this, event);
                if (!event.getBooleanExtra(TcpClient.EXTRA_ROUND_END, false)
                        || !canRetainLobbyAfterRound())
                    return;
            }
            if (mUseNetwork && mReady && networkServicesReady()) {
                event = mIsServer ? mTcpServer.getScheduledGameStart()
                        : mTcpClient.consumePendingGameStart(0);
                if (event != null)
                    mUDPUpdateReceiver.onReceive(this, event);
            }
        }
        // A synchronized peer STARTGAME must be applied before its retained
        // ENDGAME. That start installs the listener/UI token which authenticates
        // the terminal event and prevents it crossing into a dedicated round.
        consumePendingPeerEndGame();
        if (mUDPListenerService != null) {
            Intent completed = mUDPListenerService.consumePendingRoundComplete();
            if (completed != null) mUDPUpdateReceiver.onReceive(this, completed);
        }
    }

    private void consumePendingPeerEndGame() {
        if (mUDPListenerService == null)
            return;
        Intent event = mUDPListenerService.consumePendingPeerEndGame();
        if (event != null)
            mUDPUpdateReceiver.onReceive(this, event);
    }

    private void setupTcpServerServiceConnection() {
        if (mTcpServerServiceBound) return;
        mTcpServerServiceConnection = createTcpServerServiceConnection();
        Intent serviceIntent = new Intent(getBaseContext(), TcpServer.class);
        startService(serviceIntent);
        mTcpServerServiceBound = bindService(serviceIntent, mTcpServerServiceConnection, BIND_AUTO_CREATE);
        if (!mTcpServerServiceBound)
            mTcpServerServiceConnection = null;
    }

    private ServiceConnection createTcpServerServiceConnection() {
        return new ServiceConnection() {

            @Override
            public void onServiceConnected(ComponentName componentName, IBinder service) {
                if (mTcpServerServiceConnection != this || !mTcpServerServiceBound
                        || isFinishing() || isDestroyed())
                    return;
                mTcpServer = ((TcpServer.LocalBinder) service).getService();
                mTcpServer.setDedicated(false);
                startPeerUdpServerIfTcpReady();
                consumePendingServerEvent();
            }

            @Override
            public void onServiceDisconnected(ComponentName componentName) {
                if (mTcpServerServiceConnection != this || !mTcpServerServiceBound
                        || isFinishing() || isDestroyed())
                    return;
                mTcpServer = null;
            }
        };
    }

    private void unbindUDPService() {
        if (!mUDPServiceBound) return;
        try {
            unbindService(mUDPServiceConnection);
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "UDP service was already unbound", e);
        } finally {
            mUDPServiceBound = false;
            mUDPServiceConnection = null;
            mUDPListenerService = null;
        }
    }

    private void unbindTcpClientService() {
        if (!mTcpClientServiceBound) return;
        try {
            unbindService(mTcpClientServiceConnection);
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "TCP client service was already unbound", e);
        } finally {
            mTcpClientServiceBound = false;
            mTcpClientServiceConnection = null;
            mTcpClient = null;
            if (mAppUpdates != null) mAppUpdates.onSourceChanged();
        }
    }

    private void unbindTcpServerService() {
        if (!mTcpServerServiceBound) return;
        try {
            unbindService(mTcpServerServiceConnection);
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "TCP server service was already unbound", e);
        } finally {
            mTcpServerServiceBound = false;
            mTcpServerServiceConnection = null;
            mTcpServer = null;
        }
    }

    // These services are intentionally kept alive while moving between the player and
    // dedicated-host screens.  Once the player task is actually finishing, however,
    // leaving them started keeps sockets and receivers alive with no UI to own them.
    private void stopNetworkServices() {
        stopService(new Intent(getBaseContext(), UDPListenerService.class));
        stopService(new Intent(getBaseContext(), TcpClient.class));
        stopService(new Intent(getBaseContext(), TcpServer.class));
    }

    private boolean networkServicesReady() {
        return mUDPListenerService != null && mTcpClient != null && mTcpServer != null;
    }

    /** Keep an idle, foreground player available for a nearby host invitation. */
    private void startGameInviteListening() {
        if (mUDPListenerService != null && mUseNetwork && !mReady && !mIsServer
                && Globals.getInstance().mGameState == Globals.GAME_STATE_NONE)
            mUDPListenerService.startGameInviteListener();
    }

    private boolean isWifiConnected() {
        ConnectivityManager manager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkInfo wifi = manager == null ? null : manager.getNetworkInfo(ConnectivityManager.TYPE_WIFI);
        return wifi != null && wifi.isConnected();
    }

    private boolean isPhoneHotspotActive() {
        return Globals.getWifiInterfaceAddress() != null && !isWifiConnected();
    }

    private boolean isGameNetworkAvailable() {
        return isWifiConnected() || mPhoneHubMode && isPhoneHotspotActive()
                || GameRelayService.reachable(Globals.getInstance().mServerIP);
    }

    private void openPhoneHotspotSettings() {
        Intent tetherSettings = new Intent("android.settings.TETHER_SETTINGS");
        Intent fallback = new Intent(Settings.ACTION_WIRELESS_SETTINGS);
        try {
            if (tetherSettings.resolveActivity(getPackageManager()) != null)
                startActivity(tetherSettings);
            else
                startActivity(fallback);
            Toast.makeText(getApplicationContext(), R.string.phone_hub_enable_instruction,
                    Toast.LENGTH_LONG).show();
        } catch (ActivityNotFoundException | SecurityException e) {
            Log.w(TAG, "Unable to open hotspot settings", e);
            Toast.makeText(getApplicationContext(), R.string.phone_hub_settings_unavailable,
                    Toast.LENGTH_LONG).show();
        }
    }

    /**
     * A Network Options tap is an explicit request to join a field hub. Start
     * a fresh Recoil scan/association, then open the normal menu as soon as
     * Android reports Wi-Fi connected instead of requiring another tap.
     */
    private void requestNetworkOptions() {
        if (mPhoneHubMode) {
            mUseHubAutoJoin = false;
            if (isGameNetworkAvailable())
                showNetworkOptionsPopup();
            else
                openPhoneHotspotSettings();
            return;
        }
        mUseHubAutoJoin = true;
        if (isWifiConnected()) {
            cancelNetworkOptionsWifiWait();
            showNetworkOptionsPopup();
            return;
        }
        if (mRecoilWifiAutoJoiner != null)
            mRecoilWifiAutoJoiner.scanAndJoinNow();
        Toast.makeText(getApplicationContext(), R.string.wifi_connecting_recoil,
                Toast.LENGTH_SHORT).show();
        updateTeamAssignmentScanButton();
        waitForRecoilWifiThenOpenNetworkOptions();
    }

    private void waitForRecoilWifiThenOpenNetworkOptions() {
        cancelNetworkOptionsWifiWait();
        mNetworkOptionsWifiWaitUntil = SystemClock.elapsedRealtime() + NETWORK_OPTIONS_WIFI_WAIT_MS;
        mNetworkOptionsWifiWaitRunnable = new Runnable() {
            @Override
            public void run() {
                if (mNetworkOptionsWifiWaitRunnable != this)
                    return;
                if (!mActivityResumed || isFinishing() || isDestroyed()) {
                    cancelNetworkOptionsWifiWait();
                    return;
                }
                if (isWifiConnected()) {
                    cancelNetworkOptionsWifiWait();
                    showNetworkOptionsPopup();
                    return;
                }
                if (SystemClock.elapsedRealtime() >= mNetworkOptionsWifiWaitUntil) {
                    cancelNetworkOptionsWifiWait();
                    Toast.makeText(getApplicationContext(), R.string.error_recoil_wifi_not_found,
                            Toast.LENGTH_LONG).show();
                    return;
                }
                mNetworkOptionsHandler.postDelayed(this, NETWORK_OPTIONS_WIFI_POLL_MS);
            }
        };
        mNetworkOptionsHandler.post(mNetworkOptionsWifiWaitRunnable);
    }

    private void cancelNetworkOptionsWifiWait() {
        if (mNetworkOptionsWifiWaitRunnable != null) {
            mNetworkOptionsHandler.removeCallbacks(mNetworkOptionsWifiWaitRunnable);
            mNetworkOptionsWifiWaitRunnable = null;
        }
        mNetworkOptionsWifiWaitUntil = 0;
    }

    private void showNetworkOptionsPopup() {
        if (!isGameNetworkAvailable() || mUseNetworkingButton == null)
            return;
        if (mNetworkPopup == null) {
            mNetworkPopup = new PopupMenu(this, mUseNetworkingButton);
            mNetworkPopup.setOnMenuItemClickListener(this);
            setNetworkMenu(NETWORK_TYPE_ENABLED);
        }
        if (!mUseNetwork) {
            mUseNetwork = true;
            mUseNetworkingButton.setText(R.string.network_menu_button);
            displayAllNetworkingOptions(true);
            setNetworkMenu(NETWORK_TYPE_ENABLED);
            startGameInviteListening();
        }
        mNetworkPopup.show();
        setTeam();
    }

    private void showGameInvite(Intent invite) {
        if (AdbUpdateReceiver.held()) return;
        if (invite == null || !mUseNetwork || !mActivityResumed || !mCommunicating || mReady || mIsServer
                || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
            return;
        String serverAddress = invite.getStringExtra(UDPListenerService.INTENT_SERVERIP);
        String roundToken = invite.getStringExtra(UDPListenerService.INTENT_GAME_INVITE_TOKEN);
        if (serverAddress == null || serverAddress.trim().isEmpty()
                || !TcpServer.isValidRoundToken(roundToken)
                || mUDPListenerService != null && mUDPListenerService.isRoundComplete(roundToken))
            return;
        serverAddress = serverAddress.trim();
        if (!mMatchSession.allowsHost(serverAddress)) return;
        final String inviteID = serverAddress + ":" + roundToken;
        long now = SystemClock.elapsedRealtime();
        if (inviteID.equals(mPendingGameInviteID) || (inviteID.equals(mDismissedGameInviteID)
                && now < mDismissedGameInviteUntil))
            return;
        // One explicit decision is safer than stacking prompts from several
        // hosts broadcasting at the same time.
        if (mGameInviteDialog != null)
            return;
        if (Globals.getInstance().mPlayerID <= 0
                || !Globals.isValidPlayerID(Globals.getInstance().mPlayerID)) {
            Toast.makeText(getApplicationContext(), R.string.game_invite_select_team,
                    Toast.LENGTH_LONG).show();
            rememberDismissedGameInvite(inviteID);
            return;
        }
        if (!isWifiConnected()) {
            Toast.makeText(getApplicationContext(), R.string.error_no_wifi, Toast.LENGTH_LONG).show();
            rememberDismissedGameInvite(inviteID);
            return;
        }

        final String invitedServer = serverAddress;
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.game_invite_title)
                .setMessage(getString(R.string.game_invite_message, 10))
                .setPositiveButton(R.string.game_invite_join_now, null)
                .setNegativeButton(R.string.game_invite_decline, null)
                .create();
        mPendingGameInviteID = inviteID;
        mGameInviteDialog = dialog;
        dialog.setOnShowListener(ignored -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view ->
                    acceptGameInvite(dialog, invitedServer, inviteID));
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(view ->
                    dismissGameInvite(dialog, inviteID, true));
        });
        dialog.setOnCancelListener(ignored -> dismissGameInvite(dialog, inviteID, true));
        dialog.show();
        startGameInviteCountdown(dialog, invitedServer, inviteID);
    }

    /** Immediately join a nearby peer lobby announced while this player is idle. */
    private void joinNearbyLobby(Intent invite) {
        if (invite == null || !mUseNetwork || !mActivityResumed || mReady || mIsServer
                || mPeerHostCreationPending || mManualPhoneHost
                || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
            return;
        String serverAddress = invite.getStringExtra(UDPListenerService.INTENT_SERVERIP);
        if (serverAddress == null || serverAddress.trim().isEmpty()
                || Globals.getInstance().mPlayerID <= 0
                || !Globals.isValidPlayerID(Globals.getInstance().mPlayerID)
                || !isGameNetworkAvailable() || !networkServicesReady())
            return;
        final InetAddress host;
        try {
            host = InetAddress.getByName(serverAddress.trim());
        } catch (UnknownHostException | SecurityException e) {
            Log.w(TAG, "Ignoring invalid nearby lobby host", e);
            return;
        }
        long now = SystemClock.elapsedRealtime();
        SharedLobby.Host selected = mSharedLobby.best(now);
        if (!allowsMatchHost(host) || !mMatchSession.active()
                && (mSharedLobby.isBackedOff(host, now)
                || selected != null && !selected.address.equals(host))) return;
        mUseNetwork = true;
        mUseNetworkingButton.setText(R.string.network_menu_button);
        displayAllNetworkingOptions(true);
        mReady = true;
        mLobbyTarget = host;
        mLobbyConnectionDeadline = SystemClock.elapsedRealtime() + SharedLobby.CONNECTION_TIMEOUT_MS;
        setReady();
        if (!mUDPListenerService.joinLobbyInvite(host)) {
            mReady = false;
            setReady(false);
            return;
        }
        setNetworkMenu(NETWORK_TYPE_JOINING);
    }

    /** Move an idle lobby to the preferred laptop or manually selected phone. */
    private void joinLobbyTakeover(Intent takeover) {
        if (takeover == null || !mActivityResumed || !mUseNetwork || !mReady
                || mLobbyTakeoverPending
                || hasCommittedRound()
                || !networkServicesReady() || !isGameNetworkAvailable())
            return;
        String serverAddress = takeover.getStringExtra(UDPListenerService.INTENT_SERVERIP);
        if (serverAddress == null || serverAddress.trim().isEmpty())
            return;
        final InetAddress host;
        try {
            host = InetAddress.getByName(serverAddress.trim());
        } catch (UnknownHostException | SecurityException e) {
            Log.w(TAG, "Ignoring invalid takeover host", e);
            return;
        }
        if (!allowsMatchHost(host)) return;
        if ((mIsServer || mPeerHostCreationPending || mPeerUdpServerStarting)
                && mTcpServer != null && !mTcpServer.stopIdleLobbyForHandoff()) return;
        // Do not broadcast SERVERCANCEL: all players are already migrating to
        // the preferred host. Closing the peer listener releases its port and TCP
        // clients without resetting their UDP handoff state.
        mPeerHostCreationPending = false;
        mPeerUdpServerStarting = false;
        mResumePeerHostSince = -1;
        clearManualPhoneHost();
        mLobbyTarget = host;
        mLobbyConnectionDeadline = SystemClock.elapsedRealtime() + SharedLobby.CONNECTION_TIMEOUT_MS;
        if (mTcpServer != null)
            mTcpServer.stopTcpServer();
        if (mTcpClient != null)
            mTcpClient.stopTcpClient();
        mIsServer = false;
        mLobbyJoined = false;
        mLobbyNotice = getString(R.string.lobby_updating);
        mLobbyTakeoverPending = mUDPListenerService.joinServerAfterHostTakeover(host);
        if (!mLobbyTakeoverPending) {
            mReady = false;
            setReady(false);
            return;
        }
        setReady();
        setNetworkMenu(NETWORK_TYPE_JOINING);
    }

    private void startGameInviteCountdown(AlertDialog dialog, String serverAddress, String inviteID) {
        if (mGameInviteTimer != null)
            mGameInviteTimer.cancel();
        mGameInviteTimer = new CountDownTimer(GAME_INVITE_AUTO_JOIN_DELAY_MS, 1_000) {
            @Override public void onTick(long millisUntilFinished) {
                if (mGameInviteTimer != this || mGameInviteDialog != dialog)
                    return;
                long seconds = (millisUntilFinished + 999) / 1000;
                dialog.setMessage(getString(R.string.game_invite_message, seconds));
            }

            @Override public void onFinish() {
                if (mGameInviteTimer != this || mGameInviteDialog != dialog)
                    return;
                mGameInviteTimer = null;
                acceptGameInvite(dialog, serverAddress, inviteID);
            }
        };
        mGameInviteTimer.start();
    }

    private void acceptGameInvite(AlertDialog dialog, String serverAddress, String inviteID) {
        if (mGameInviteDialog != dialog)
            return;
        dismissGameInvite(dialog, inviteID, false);
        if (isFinishing() || isDestroyed() || !mUseNetwork || !mActivityResumed || mReady || mIsServer
                || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
            return;
        if (mUDPListenerService == null || mTcpClient == null || !isWifiConnected()) {
            Toast.makeText(getApplicationContext(), R.string.error_join, Toast.LENGTH_LONG).show();
            startGameInviteListening();
            return;
        }
        final InetAddress host;
        try {
            host = InetAddress.getByName(serverAddress);
        } catch (UnknownHostException | SecurityException e) {
            Log.w(TAG, "Ignoring invalid game invitation host", e);
            Toast.makeText(getApplicationContext(), R.string.error_join, Toast.LENGTH_LONG).show();
            startGameInviteListening();
            return;
        }
        if (!allowsMatchHost(host)) return;
        mUseNetwork = true;
        if (mUseNetworkingButton != null)
            mUseNetworkingButton.setText(R.string.network_menu_button);
        displayAllNetworkingOptions(true);
        mReady = true;
        setReady();
        if (!mUDPListenerService.joinGameInvite(host)) {
            mReady = false;
            mJoinedFromGameInvite = false;
            setReady(false);
            Toast.makeText(getApplicationContext(), R.string.error_join, Toast.LENGTH_LONG).show();
            return;
        }
        mJoinedFromGameInvite = true;
        setNetworkMenu(NETWORK_TYPE_JOINING);
        Toast.makeText(getApplicationContext(), R.string.game_invite_joining, Toast.LENGTH_SHORT).show();
    }

    private void dismissGameInvite(AlertDialog dialog, String inviteID, boolean declined) {
        if (mGameInviteDialog != dialog)
            return;
        if (mGameInviteTimer != null) {
            mGameInviteTimer.cancel();
            mGameInviteTimer = null;
        }
        mGameInviteDialog = null;
        mPendingGameInviteID = null;
        if (declined)
            rememberDismissedGameInvite(inviteID);
        if (dialog.isShowing())
            dialog.dismiss();
    }

    private void rememberDismissedGameInvite(String inviteID) {
        mDismissedGameInviteID = inviteID;
        mDismissedGameInviteUntil = SystemClock.elapsedRealtime()
                + GAME_INVITE_DECLINE_SUPPRESSION_MS;
    }

    private boolean isDedicatedServerConnection() {
        return mTcpClient != null && mTcpClient.isDedicatedServer();
    }

    /** Reliable setup TCP carries statistics without delaying UDP combat. */
    private boolean canReportHostedTelemetry() {
        return mUseNetwork && !mStartGameTimer && !roundEndReportPending()
                && (mIsServer ? mTcpServer != null : mTcpClient != null)
                && Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING;
    }

    private void reportHostedShots(int count) {
        if (!canReportHostedTelemetry()) return;
        if (mIsServer && mTcpServer != null) mTcpServer.reportLocalRoundShots(count);
        else mTcpClient.reportHostedShots(count);
    }

    private void reportHostedHit(int hitSource, byte hitData, byte attackerID) {
        if (!canReportHostedTelemetry())
            return;
        if (mIsServer && mTcpServer != null) {
            if (hitSource != Globals.GRENADE_PLAYER_ID)
                mTcpServer.reportLocalRoundHit(attackerID & 0xff);
        } else if (hitSource == Globals.GRENADE_PLAYER_ID)
            mTcpClient.reportHostedGrenadeHit((hitData & 0xf0) >> 4);
        else
            mTcpClient.reportHostedHit(attackerID & 0xff);
    }

    private void sendUDPMessage(String message, byte playerID) {
        if (mUDPListenerService != null)
            mUDPListenerService.sendUDPMessage(message, playerID);
    }

    private void sendUDPMessageAll(String message) {
        if (mUDPListenerService != null)
            mUDPListenerService.sendUDPMessageAll(message);
    }

    private int currentDeathCount() {
        return mHasLivesLimit ? Math.max(0, mLives - mEliminationCount)
                : Math.max(0, mEliminationCount);
    }

    /** Refresh the local row carried by every protocol-21 redundant snapshot. */
    private void publishPeerRuntimeState() {
        int shots = (mLastShotCount & 0xff)
                + (isLocalBoss() && mSecondaryCommunicating
                ? mSecondaryLastShotCount & 0xff : 0);
        if (mUDPListenerService != null && mUseNetwork)
            mUDPListenerService.updatePeerRuntimeState(mScore, currentDeathCount(), mHealth,
                    mShield + mRespawnShieldBonus + mPowerupShieldBonus, Math.min(255, shots),
                    Globals.getInstance().mGameState);
    }

    private void publishCtfState() {
        if (mUDPListenerService != null && mUseNetwork)
            mUDPListenerService.updatePeerCtfState(mCarriedFlagTeam, mCtfCaptures);
    }

    private void endUDPGame() {
        if (requestPeerOrderedRoundEnd()) return;
        if (mUDPListenerService != null)
            mUDPListenerService.endGame();
    }

    private boolean requestPeerOrderedRoundEnd() {
        return requestPeerOrderedRoundEnd(null);
    }

    private boolean canHostCancelCountdown(String roundToken) {
        return mUseNetwork && mIsServer && mStartGameTimer && mTcpServer != null
                && Globals.getInstance().mGameState != Globals.GAME_STATE_NONE
                && roundToken != null && roundToken.equals(mActivePeerRoundToken)
                && mTcpServer.canCancelGameBeforeStart(roundToken);
    }

    private boolean requestPeerOrderedRoundEnd(String countdownToken) {
        boolean cancelCountdown = countdownToken != null;
        if (cancelCountdown && !canHostCancelCountdown(countdownToken)) return false;
        if (mPeerOrderedEndPending) return true;
        if (!mIsServer || mTcpServer == null || mStartGameTimer && !cancelCountdown
                || Globals.getInstance().mGameState == Globals.GAME_STATE_NONE) return false;
        Globals globals = Globals.getInstance();
        int team = globals.calcNetworkTeam(globals.mPlayerID);
        GameOutcome.Result outcome = cancelCountdown ? GameOutcome.Result.UNKNOWN : completedRoundOutcome();
        if (!(cancelCountdown ? mTcpServer.cancelGameBeforeStart(countdownToken)
                : mTcpServer.requestOrderedRoundEnd())) return false;
        // The worker retires the shared roster and balanced assignments before
        // its completion broadcast. Preserve the player's actual round team
        // and outcome before that asynchronous cleanup can change them.
        mPeerOrderedEndTeam = team;
        mPeerOrderedEndOutcome = outcome;
        mPeerOrderedEndPending = true;
        freezeRoundGameplayForReport();
        if (cancelCountdown) {
            resetGameStartCountdownSpeech();
            updateInGameEndControl();
        }
        final long generation = mGameControlGeneration;
        mLobbyHandler.postDelayed(() -> {
            if (!mPeerOrderedEndPending || mPeerOrderedEndDelivered
                    || generation != mGameControlGeneration
                    || Globals.getInstance().mGameState == Globals.GAME_STATE_NONE) return;
            // A broken control connection must not hold a finished phone round
            // open forever. Any frozen local report remains useful, while
            // clients lacking it explicitly show limited local statistics.
            Log.w(TAG, "Round report delivery timed out; finishing locally");
            mPeerOrderedEndDelivered = true;
            endGame();
        }, 2000L);
        return true;
    }

    private boolean roundEndReportPending() {
        return mPeerOrderedEndPending || mClientRoundEndPending;
    }

    /** Stop play while the retained lobby connection receives the final report. */
    private void freezeRoundGameplayForReport() {
        if (mSpawnTimer != null) {
            mSpawnTimer.cancel();
            mSpawnTimer = null;
        }
        stopRespawnQrVoiceReminder();
        stopInactivityVoiceReminder();
        stopFlagSiren();
        cancelShieldRegeneration();
        cancelHealthRegeneration();
        if (mGameCountdownTimer != null) {
            mGameCountdownTimer.cancel();
            mGameCountdownTimer = null;
        }
        mGameTimerRunning = false;
        mGameTimer.stop();
        hidePowerupQrScanner();
        startReload(RELOADING_STATE_ELIMINATED);
        hideReloadProgress();
    }

    private boolean awaitClientRoundReport() {
        if (mIsServer || !mUseNetwork || mStartGameTimer || mClientRoundEndDelivered
                || Globals.getInstance().mGameState == Globals.GAME_STATE_NONE
                || !TcpServer.isValidRoundToken(mActivePeerRoundToken)
                || mTcpClient == null || !mTcpClient.hasLobbyConnection()) return false;
        if (mClientRoundEndPending) return true;
        Globals globals = Globals.getInstance();
        mClientRoundEndToken = mActivePeerRoundToken;
        mClientRoundEndTeam = globals.calcNetworkTeam(globals.mPlayerID);
        mClientRoundEndOutcome = completedRoundOutcome();
        mClientRoundEndPending = true;
        freezeRoundGameplayForReport();
        final long generation = mGameControlGeneration;
        final String token = mClientRoundEndToken;
        mClientRoundEndTimeout = () -> {
            if (!mClientRoundEndPending
                    || generation != mGameControlGeneration
                    || !token.equals(mActivePeerRoundToken)
                    || !token.equals(mClientRoundEndToken)
                    || Globals.getInstance().mGameState == Globals.GAME_STATE_NONE) return;
            Log.w(TAG, "Final host report did not arrive; using available round statistics");
            if (mClientFinalScoreboardOutcome != null)
                mClientRoundEndOutcome = mClientFinalScoreboardOutcome;
            mClientRoundEndDelivered = true;
            endGame();
        };
        mLobbyHandler.postDelayed(mClientRoundEndTimeout, 2000L);
        return true;
    }

    private void resetClientRoundReportWait() {
        if (mClientRoundEndTimeout != null)
            mLobbyHandler.removeCallbacks(mClientRoundEndTimeout);
        mClientRoundEndTimeout = null;
        mClientRoundEndPending = mClientRoundEndDelivered = false;
        mClientRoundEndToken = null;
        mClientRoundEndTeam = 0;
        mClientRoundEndOutcome = null;
        mClientFinalScoreboardOutcome = null;
    }

    /** Final TCP scoreboard snapshots may repair scores, never combat events. */
    private void captureFinalClientScoreboard(String message) {
        if (!mClientRoundEndPending || message == null) return;
        try {
            JSONObject game = TcpJson.parseObject(message);
            if (game.has(TcpServer.JSON_ROUND_TOKEN)
                    && !mClientRoundEndToken.equals(game.getString(TcpServer.JSON_ROUND_TOKEN))) return;
            JSONArray players = game.getJSONArray(TcpServer.JSON_PLAYERDATA);
            if (players.length() > Globals.MAX_PLAYER_ID) return;
            int[] scores = new int[Globals.MAX_PLAYER_ID + 1];
            int[] deaths = new int[scores.length];
            Arrays.fill(scores, -1);
            Globals globals = Globals.getInstance();
            int localId = globals.mPlayerID & 255;
            int mode = globals.mGameMode;
            long[] teamScores = new long[5];
            boolean[] teamsSeen = new boolean[5];
            for (int index = 0; index < players.length(); index++) {
                JSONObject player = players.getJSONObject(index);
                int id = TcpJson.getInt(player, TcpServer.JSON_PLAYERID);
                int points = TcpJson.getInt(player, TcpServer.JSON_PLAYERPOINTS);
                int died = TcpJson.getInt(player, TcpServer.JSON_PLAYERELIMINATED);
                if (id < 1 || !Globals.isValidPlayerID(id) || scores[id] >= 0
                        || points < 0 || points > Globals.MAX_SCOREBOARD_VALUE
                        || died < 0 || died > Globals.MAX_SCOREBOARD_VALUE) return;
                TcpJson.getPlayerName(player, TcpServer.JSON_PLAYERNAME);
                scores[id] = points;
                deaths[id] = died;
                int team = globals.calcNetworkTeam((byte) id);
                if (team > 0 && team < teamScores.length) {
                    teamScores[team] += points;
                    teamsSeen[team] = true;
                }
            }
            if (localId < 1 || localId >= scores.length || scores[localId] < 0) return;
            mScore = scores[localId];
            mScoreTV.setText(String.valueOf(mScore));
            mEliminationCount = mHasLivesLimit ? Math.max(0, mLives - deaths[localId]) : deaths[localId];
            mEliminationCountTV.setText(String.valueOf(mEliminationCount));
            GameOutcome.Result result = GameOutcome.Result.UNKNOWN;
            if (mHasLivesLimit && mEliminationCount <= 0 || globals.mInfectionMode) {
                result = completedRoundOutcome();
            } else if (mode == Globals.GAME_MODE_FFA) {
                result = GameOutcome.result(globals, globals.mPlayerID, mScore, mTeamScore, scores);
            } else if ((mode == Globals.GAME_MODE_2TEAMS || mode == Globals.GAME_MODE_4TEAMS)
                    && mClientRoundEndTeam > 0 && mClientRoundEndTeam <= mode) {
                long localScore = teamScores[mClientRoundEndTeam];
                mTeamScore = (int) Math.min(Globals.MAX_TEAM_SCOREBOARD_VALUE, localScore);
                mTeamScoreTV.setText(String.valueOf(mTeamScore));
                boolean opponent = false, tied = false;
                for (int team = 1; team <= mode; team++) {
                    if (team == mClientRoundEndTeam || !teamsSeen[team]) continue;
                    opponent = true;
                    if (teamScores[team] > localScore) { result = GameOutcome.Result.LOST; break; }
                    if (teamScores[team] == localScore) tied = true;
                }
                if (result != GameOutcome.Result.LOST && opponent)
                    result = tied ? GameOutcome.Result.TIED : GameOutcome.Result.WON;
            }
            if (result != GameOutcome.Result.UNKNOWN) mClientFinalScoreboardOutcome = result;
        } catch (JSONException | RuntimeException invalid) {
            Log.w(TAG, "Ignoring invalid final scoreboard", invalid);
        }
    }

    private void endUDPScanning() {
        if (mUDPListenerService != null)
            mUDPListenerService.endScanning();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        GameRelayService.initialize(this);
        BluetoothLeService.setFireTimingCapture(false);
        readGunDiagnosticIntent(getIntent());
        mRecoilWifiAutoJoiner = new RecoilWifiAutoJoiner(this);
        initializeSoundPool();
        initializeCountdownSpeech();
        setContentView(R.layout.activity_fullscreen);
        mEventKiosk = new EventKioskController(this, () -> {syncEventControls();renderLobby();});
        mFragmentMgr = getSupportFragmentManager();
        minfo = findViewById(R.id.textview_info);
        mEliminationCountTV = findViewById(R.id.eliminations_count_tv);
        mReconnectButton = findViewById(R.id.reconnect_weapon_button);
        mReconnectButton.setOnClickListener((v -> {
            cancelPrimaryReconnect();
            if (sharedPreferences == null)
                sharedPreferences = getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
            String savedAddress = readStringPreference(sharedPreferences, PREF_DEVICE_ADDRESS, "");
            mDeviceAddress = normalizeBluetoothAddress(savedAddress);
            if (!mDeviceAddress.equals(savedAddress))
                sharedPreferences.edit().putString(PREF_DEVICE_ADDRESS, mDeviceAddress).apply();
            if (mDeviceAddress != null && !mDeviceAddress.isEmpty())
                connectWeapon();
            else {
                mReconnectButton.setVisibility(View.GONE);
            }
        }));
        mConnectButton = findViewById(R.id.connect_weapon_button);
        if (mConnectButton != null) {
            mConnectButton.setOnClickListener((v -> {
                cancelPrimaryReconnect();
                mDeviceAddress = "";
                connectWeapon();
            }));
        }
        mQRConnectButton = findViewById(R.id.connect_qr_weapon_button);
        if (mQRConnectButton != null) {
            mQRConnectButton.setOnClickListener((v -> {
                try {
                    Intent intent = new Intent("com.google.zxing.client.android.SCAN");
                    intent.putExtra("SCAN_MODE", "QR_CODE_MODE"); // "PRODUCT_MODE for bar codes
                    startActivityForResult(intent, REQUEST_QR_SCAN);
                } catch (ActivityNotFoundException | SecurityException e) {
                    Log.w(TAG, "QR scanner is unavailable", e);
                    Uri marketUri = Uri.parse("market://details?id=com.google.zxing.client.android");
                    Intent marketIntent = new Intent(Intent.ACTION_VIEW,marketUri);
                    try {
                        startActivity(marketIntent);
                    } catch (ActivityNotFoundException | SecurityException storeError) {
                        Log.w(TAG, "No accessible app store for the QR scanner", storeError);
                        Toast.makeText(getApplicationContext(), R.string.error_qr_scanner_unavailable,
                                Toast.LENGTH_LONG).show();
                    }
                }
            }));
        }
        mDedicatedServerButton = findViewById(R.id.dedicated_server_button);
        if (mDedicatedServerButton != null) {
            mDedicatedServerButton.setOnClickListener((v -> {
                if (mMatchSession.active()) return;
                unbindUDPService();
                unbindTcpClientService();
                unbindTcpServerService();
                startActivity(new Intent(FullscreenActivity.this, DedicatedServerActivity.class));
            }));
        }
        mTeamMinusButton = findViewById(R.id.team_minus_button);
        if (mTeamMinusButton != null) {
            mTeamMinusButton.setVisibility(View.VISIBLE);
            mTeamMinusButton.setOnClickListener((v -> {
                if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
                    return;
                if (Globals.getInstance().mPlayerID > (byte)1)
                    Globals.getInstance().mPlayerID--;
                else
                    Globals.getInstance().mPlayerID = Globals.MAX_PLAYER_ID;
                setTeam();
            }));
        }
        mTeamPlusButton = findViewById(R.id.team_plus_button);
        if (mTeamPlusButton != null) {
            mTeamPlusButton.setVisibility(View.VISIBLE);
            mTeamPlusButton.setOnClickListener((v -> {
                if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
                    return;
                if (Globals.getInstance().mPlayerID < Globals.MAX_PLAYER_ID)
                    Globals.getInstance().mPlayerID++;
                else
                    Globals.getInstance().mPlayerID = (byte)0x01;
                setTeam();
            }));
        }
        mTeamQrScanButton = findViewById(R.id.team_qr_scan_button);
        if (mTeamQrScanButton != null)
            mTeamQrScanButton.setOnClickListener(v -> {
                if (isCtfScanAvailable())
                    openCtfQrScanner();
                else
                    openTeamAssignmentQrScanner();
            });
        mPowerupScanButton = findViewById(R.id.powerup_scan_button);
        if (mPowerupScanButton != null)
            mPowerupScanButton.setOnClickListener(v -> {
                if (mPowerupQrScannerActive)
                    hidePowerupQrScanner();
                else
                    openPowerupQrScanner();
            });
        mPowerupSettingsButton = findViewById(R.id.powerup_settings_button);
        if (mPowerupSettingsButton != null)
            mPowerupSettingsButton.setOnClickListener(this::showPowerupSettingsMenu);
        updatePowerupSettingsButton();
        mSecondGunButton = findViewById(R.id.second_gun_button);
        if (mSecondGunButton != null)
            mSecondGunButton.setOnClickListener(v -> beginSecondGunScan());
        mStartGameButton = findViewById(R.id.start_game_button);
        if (mStartGameButton != null) {
            mStartGameButton.setOnClickListener((v -> {
                if (AdbUpdateReceiver.held()) return;
                if (mMatchSession.active()) return;
                if (Globals.getInstance().mPlayerID == 0) {
                    Toast.makeText(getApplicationContext(), getString(R.string.error_select_team), Toast.LENGTH_SHORT).show();
                    return;
                }
                if (mUseNetwork) {
                    if (!networkServicesReady()) {
                        Log.w(TAG, "Ignoring start-game request before network services are ready");
                        return;
                    }
                    if (mReady) {
                        updateSharedLobby();
                        if (mLobbyTakeoverPending) {
                            renderLobby();
                            return;
                        }
                    }
                    // In network mode, Start is also the fast path to host a
                    // lobby. Once peers have joined, the same button starts
                    // the synchronized round as usual.
                    if (!mReady) {
                        createPeerLobbyIfNeeded();
                        return;
                    }
                    if (showGameStartWaitIfNeeded())
                        return;
                    if (Globals.getInstance().mBalancedRandom && !mIsServer) {
                        Toast.makeText(getApplicationContext(), R.string.balanced_waiting_for_checkin,
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (Globals.getPlayerCount() <= 1) {
                        Toast.makeText(getApplicationContext(), getString(R.string.not_enough_players_toast), Toast.LENGTH_SHORT).show();
                        updateNetworkRosterDisplay();
                        return;
                    }
                    if (Globals.getInstance().mBossMode && !bossRosterReady()) {
                        Toast.makeText(getApplicationContext(), R.string.boss_requires_player_one,
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (Globals.getInstance().mInfectionMode && !infectionRosterReady()) {
                        Toast.makeText(getApplicationContext(), R.string.infection_requires_player_one,
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (mIsServer ? !mTcpServer.arePlayerClocksSynchronized() : !mTcpClient.isClockSynchronized()) {
                        Toast.makeText(getApplicationContext(), R.string.clock_sync_waiting, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (mIsServer && Globals.getInstance().mBalancedRandom) {
                        mTcpServer.prepareBalancedGame();
                    } else if (mIsServer)
                        mTcpServer.startGame();
                    else
                        mTcpClient.sendTCPMessage(TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_MESG + NetMsg.NETMSG_STARTGAME);
                } else {
                    if (showGameStartWaitIfNeeded())
                        return;
                    startGame();
                }
            }));
        }
        mPlayerSettingsButton = findViewById(R.id.player_settings_button);
        if (mPlayerSettingsButton != null) {
            mPlayerSettingsButton.setEnabled(false);
            mPlayerSettingsButton.setOnClickListener((v -> {
                Toast.makeText(getApplicationContext(), getString(R.string.tournament_rules_locked),
                        Toast.LENGTH_SHORT).show();
            }));
        }
        mEndGameButton = findViewById(R.id.end_game_button);
        if (mEndGameButton != null) {
            mEndGameButton.setOnClickListener((v -> confirmEndGame()));
        }
        findViewById(R.id.grenade_confirm_button).setOnClickListener(v -> confirmGrenadePairing());
        mEndNetworkGameButton = findViewById(R.id.end_network_game_button);
        if (mEndNetworkGameButton != null) {
            mEndNetworkGameButton.setOnClickListener(v -> confirmEndGame());
        }
        mShotsRemainingLabelTV = findViewById(R.id.shots_label_tv);
        mShotsRemainingTV = findViewById(R.id.shots_remaining_tv);
        mBossAmmoRow = findViewById(R.id.boss_ammo_row);
        mBossPrimaryShotsTV = findViewById(R.id.boss_primary_shots_tv);
        mBossShotModeTV = findViewById(R.id.boss_shot_mode_tv);
        mSecondGunStatusTV = findViewById(R.id.second_gun_status_tv);
        updateSecondGunControls();
        if (mShotsRemainingTV != null)
            mLobbyShotsTextSizePx = mShotsRemainingTV.getTextSize();
        mHitsTakenTV = findViewById(R.id.hits_taken_tv);
        mTeamLabelTV = findViewById(R.id.team_label_tv);
        mTeamTV = findViewById(R.id.team_tv);
        mRecoilLabelTV = findViewById(R.id.recoil_label_tv);
        mRecoilModeTV = findViewById(R.id.recoil_tv);
        mShotModeTV = findViewById(R.id.shot_mode_tv);
        mHealthLabelTV = findViewById(R.id.health_label_tv);
        mHealthBar = findViewById(R.id.health_pb);
        mShieldBar = findViewById(R.id.shield_pb);
        resetVitalStatBars();
        mReloadBar = findViewById(R.id.reload_pb);
        mLobbyShotsLabelLayoutParams = copyRelativeLayoutParams(mShotsRemainingLabelTV);
        mLobbyShotsLayoutParams = copyRelativeLayoutParams(mShotsRemainingTV);
        mLobbyReloadLayoutParams = copyRelativeLayoutParams(mReloadBar);
        mLobbyHealthLabelLayoutParams = copyRelativeLayoutParams(mHealthLabelTV);
        mLobbyRecoilLabelLayoutParams = copyRelativeLayoutParams(mRecoilLabelTV);
        mLobbyRecoilLayoutParams = copyRelativeLayoutParams(mRecoilModeTV);
        mEliminatedTV = findViewById(R.id.eliminated_tv);
        mEliminatedByTV = findViewById(R.id.eliminated_by_tv);
        mSpawnInTV = findViewById(R.id.spawn_countdown_tv);
        mRespawnQrScannerOverlay = findViewById(R.id.respawn_qr_scanner_overlay);
        mRespawnQrScanner = findViewById(R.id.respawn_qr_scanner);
        mRespawnQrScannerPrompt = findViewById(R.id.respawn_qr_scanner_prompt);
        mQrScannerCancelButton = findViewById(R.id.qr_scanner_cancel_button);
        if (mRespawnQrScanner != null)
            mRespawnQrScanner.getBarcodeView().setDecoderFactory(
                    new GameQrDecoderFactory());
        if (mQrScannerCancelButton != null)
            mQrScannerCancelButton.setOnClickListener(v -> hideQrScanner());
        mPowerupQrScannerWindow = findViewById(R.id.powerup_qr_scanner_window);
        mPowerupRoulette = findViewById(R.id.powerup_roulette);
        mPowerupEmpOverlay = findViewById(R.id.powerup_emp_overlay);
        mPowerupQrScanner = findViewById(R.id.powerup_qr_scanner);
        mPowerupQrPrompt = findViewById(R.id.powerup_qr_prompt);
        if (mPowerupQrScanner != null) {
            mPowerupQrScanner.getBarcodeView().setDecoderFactory(
                    new GameQrDecoderFactory());
            if (mPowerupQrScanner.getStatusView() != null)
                mPowerupQrScanner.getStatusView().setVisibility(View.GONE);
        }
        Button powerupQrCloseButton = findViewById(R.id.powerup_qr_close_button);
        if (powerupQrCloseButton != null)
            powerupQrCloseButton.setOnClickListener(v -> hidePowerupQrScanner());
        mHitIV = findViewById(R.id.hit_animation_iv);
        mIncomingHitFlashView = findViewById(R.id.incoming_hit_flash_view);
        mBatteryLevelIV = findViewById(R.id.battery_iv);
        mGameTimer = findViewById(R.id.game_timer_chronometer);
        mFiringModeButton = findViewById(R.id.firing_mode_button);
        if (mFiringModeButton != null) {
            mFiringModeButton.setOnClickListener(v -> {
                if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) {
                    Toast.makeText(getApplicationContext(), R.string.tournament_rules_locked,
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                PopupMenu popup = new PopupMenu(FullscreenActivity.this, v);
                MenuInflater inflater = popup.getMenuInflater();
                inflater.inflate(R.menu.firing_mode_menu, popup.getMenu());
                popup.getMenu().findItem(R.id.firing_mode_outdoor_no_cone_item)
                        .setVisible(!isLocalBoss());
                popup.getMenu().findItem(R.id.firing_mode_outdoor_with_cone_item)
                        .setVisible(isLocalBoss());
                popup.setOnMenuItemClickListener(FullscreenActivity.this);
                popup.show();
            });
        }

        showConnectLayout();
        updateBatteryDisplay();
        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        sharedPreferences = getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        mRoundBatteryPreferences = getSharedPreferences("GunBatteryRounds", Context.MODE_PRIVATE);
        try {
            mRoundGunBatteries.merge(batteryHistoryValue(new org.json.JSONArray(
                    mRoundBatteryPreferences.getString("rounds", "[]"))), null);
        } catch (org.json.JSONException | IllegalArgumentException failure) {
            Log.w(TAG, "Unable to restore gun battery rounds", failure);
        }
        mMatchSessionPreferences = getSharedPreferences("MatchSession", Context.MODE_PRIVATE);
        mMatchSession = new MatchSessionLock(mMatchSessionPreferences.getString("host", null),
                mMatchSessionPreferences.getString("token", null));
        // The original host can reopen its lobby after a process restart;
        // participants must reconnect to it before choosing another game.
        if (mMatchSessionPreferences.getBoolean("owner", false)
                && Globals.getInstance().mGameState == Globals.GAME_STATE_NONE) releaseMatch();
        restoreSavedProfile();
        Globals globals = Globals.getInstance();
        int savedPlayerID = readIntPreference(sharedPreferences, PREF_PLAYER_ID, 0);
        globals.mPlayerID = Globals.isValidPlayerID(savedPlayerID) ? (byte) savedPlayerID : 0;
        globals.mVibrateOnHit = readBooleanPreference(sharedPreferences,
                PREF_VIBRATE_ON_HIT, true);
        int savedGameMode = readIntPreference(sharedPreferences, PREF_GAME_MODE,
                Globals.GAME_MODE_2TEAMS);
        globals.mGameMode = Globals.isValidGameMode(savedGameMode)
                ? savedGameMode : Globals.GAME_MODE_2TEAMS;
        globals.mTournamentMode = readBooleanPreference(sharedPreferences,
                PREF_TOURNAMENT_MODE, true);
        globals.mBossMode = globals.mTournamentMode
                && readBooleanPreference(sharedPreferences, PREF_BOSS_MODE, false);
        globals.mCaptureTheFlag = globals.mTournamentMode && !globals.mBossMode
                && readBooleanPreference(sharedPreferences, PREF_CTF_MODE, false);
        globals.mInfectionMode = globals.mTournamentMode && !globals.mBossMode
                && !globals.mCaptureTheFlag
                && readBooleanPreference(sharedPreferences, PREF_INFECTION_MODE, false);
        globals.resetInfectedPlayers();
        globals.mBossHunterCount = -1;
        if (globals.mTournamentMode)
            globals.applyTournamentRules();
        else
            globals.applyClassicRules(globals.mGameMode);
        sharedPreferences.edit().putInt(PREF_GAME_MODE, globals.mGameMode)
                .putBoolean(PREF_TOURNAMENT_MODE, globals.mTournamentMode).apply();
        globals.mBalancedRandom = !globals.mBossMode && !globals.mCaptureTheFlag && !globals.mInfectionMode
                && globals.mGameMode == Globals.GAME_MODE_2TEAMS
                && readBooleanPreference(sharedPreferences, PREF_BALANCED_MODE, false);
        globals.mBalancedRequireQr = readBooleanPreference(sharedPreferences, PREF_BALANCED_QR, true);
        globals.clearBalancedAssignments();
        int savedPowerupCount = readIntPreference(sharedPreferences, PREF_POWERUP_QR_REQUIRED, 0);
        globals.mPowerupQrRequired = PowerupQrProgress.isValidRequiredCount(savedPowerupCount)
                ? savedPowerupCount : 0;
        globals.mRespawnQrEnabled = readBooleanPreference(sharedPreferences, PREF_RESPAWN_QR_ENABLED, true);
        int savedGrenadeDamage = readIntPreference(sharedPreferences, PREF_GRENADE_DAMAGE,
                Globals.DAMAGE_PER_HIT);
        globals.mGrenadeDamage = Globals.isValidGrenadeDamage(savedGrenadeDamage)
                ? savedGrenadeDamage : Globals.DAMAGE_PER_HIT;
        applyBossWeaponRole();
        mRecoilEnabled = true;
        getFiringMode();
        Globals.getInstance().mGameLimit = Globals.GAME_LIMIT_NONE;
        int savedTimeLimit = readIntPreference(sharedPreferences, PREF_LIMIT_TIME,
                DEFAULT_TIME_LIMIT_MINUTES);
        Globals.getInstance().mTimeLimit = Globals.isValidGameLimit(savedTimeLimit) ? savedTimeLimit : 0;
        if (Globals.getInstance().mTimeLimit != 0)
            Globals.getInstance().mGameLimit += Globals.GAME_LIMIT_TIME;
        int savedLivesLimit = readIntPreference(sharedPreferences, PREF_LIMIT_LIVES, 0);
        Globals.getInstance().mLivesLimit = Globals.isValidGameLimit(savedLivesLimit) ? savedLivesLimit : 0;
        if (Globals.getInstance().mLivesLimit != 0)
            Globals.getInstance().mGameLimit += Globals.GAME_LIMIT_LIVES;
        int savedScoreLimit = readIntPreference(sharedPreferences, PREF_LIMIT_SCORE, 0);
        Globals.getInstance().mScoreLimit = Globals.isValidGameLimit(savedScoreLimit) ? savedScoreLimit : 0;
        if (Globals.getInstance().mScoreLimit != 0)
            Globals.getInstance().mGameLimit += Globals.GAME_LIMIT_SCORE;
        if (globals.mInfectionMode)
            globals.applyInfectionGameLimits();
        if (mDeviceAddress != null && !mDeviceAddress.isEmpty()) {
            mReconnectButton.setVisibility(View.VISIBLE);
        } else {
            mReconnectButton.setVisibility(View.GONE);
        }

        try {
            // Display app version
            PackageInfo pInfo = this.getPackageManager().getPackageInfo(getPackageName(), 0);
            TextView versionTextView = findViewById(R.id.version_tv);
            versionTextView.setText(pInfo.versionName);
        } catch (PackageManager.NameNotFoundException e) {
            e.printStackTrace();
        }

        mNetworkStatusIV = findViewById(R.id.network_status_iv);
        mNetworkPlayerCountTV = findViewById(R.id.player_count_tv);
        mGpsCoordinatesTV = findViewById(R.id.gps_coordinates_tv);
        mUseNetworkingButton = findViewById(R.id.use_network_button);
        if (mUseNetworkingButton != null) {
            mUseNetworkingButton.setOnClickListener(v -> requestNetworkOptions());
        }
        mGameModeLabelTV = findViewById(R.id.game_mode_label_tv);
        mGameModeTV = findViewById(R.id.game_mode_tv);
        View.OnClickListener gameModeClickListener = this::showGameModeMenu;
        if (mGameModeLabelTV != null)
            mGameModeLabelTV.setOnClickListener(gameModeClickListener);
        if (mGameModeTV != null)
            mGameModeTV.setOnClickListener(gameModeClickListener);
        updateGameModeDisplay();
        mScoreLabelTV = findViewById(R.id.score_label_tv);
        mScoreTV = findViewById(R.id.score_tv);
        mTeamScoreLabelTV = findViewById(R.id.team_score_label_tv);
        mTeamScoreTV = findViewById(R.id.team_score_tv);
        mHitPlayerIV = findViewById(R.id.hit_player_iv);
        mHitPlayerNameTV = findViewById(R.id.hit_player_name_tv);
        mHitConfirmationTV = findViewById(R.id.hit_confirmation_tv);
        mShotsFiredIV = findViewById(R.id.shots_fired_iv);
        mScoreIncreaseIV = findViewById(R.id.score_increase_iv);
        mScoreIncreasePlayerNameTV = findViewById(R.id.score_increase_player_name_tv);
        mServerIPTV = findViewById(R.id.server_ip_tv);
        mGameLimitButton = findViewById(R.id.game_limit_button);
        if (mGameLimitButton != null) {
            mGameLimitButton.setOnClickListener((v -> requestGameLimit()));
        }
        mGameCountDownTV = findViewById(R.id.game_countdown_tv);
        mPlayerNameTV = findViewById(R.id.player_name_label_tv);
        if (mPlayerNameTV != null)
            mPlayerNameTV.setText(Globals.getInstance().mPlayerName);
        displayAllNetworkingOptions(mUseNetwork);
        mUseNetworkingButton.setVisibility(View.VISIBLE);
        if (mUseNetwork)
            mUseNetworkingButton.setText(R.string.network_menu_button);
        setGameLimit();
        mPlayerDataButton = findViewById(R.id.player_data_button);
        if (mPlayerDataButton != null) {
            mPlayerDataButton.setOnClickListener((v -> {
                if (mUseNetwork && mTcpClient != null && mTcpClient.isDedicatedServer()) {
                    mPlayerDataRequestedUntil = SystemClock.elapsedRealtime() + 15_000;
                    mTcpClient.sendTCPMessage(TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_MESG + NetMsg.NETMSG_PLAYERDATAREQUEST);
                    // Disable the button for 1 second to prevent spamming the server
                    mPlayerDataButton.setEnabled(false);
                    new Handler().postDelayed(() -> {
                        if (!isFinishing() && !isDestroyed() && mPlayerDataButton != null)
                            mPlayerDataButton.setEnabled(true);
                    }, 1000);
                }
            }));
        }
        loadFragment();
        updatePlayerSettings();
        updateTeamAssignmentScanButton();
        initializeLobbyScreen();
        mAppUpdates = new AppUpdateController(this, this::canInstallAppUpdate,
                this::connectedLaptopUpdateEndpoint);
    }

    private LaptopUpdateSource.Endpoint connectedLaptopUpdateEndpoint() {
        Globals globals = Globals.getInstance();
        if (!mUseNetwork || mIsServer || mTcpClient == null || !mTcpClient.isDedicatedServer()
                || !mTcpClient.hasClientSession(globals.mServerIP)) return null;
        SharedLobby.Host host = mTcpClient.lobbyHost(SystemClock.elapsedRealtime());
        if (host == null || host.kind != SharedLobby.Kind.LAPTOP
                || !host.address.equals(globals.mServerIP)) return null;
        int port = globals.mMapTilePort > 0 && globals.mMapTilePort <= 65535
                ? globals.mMapTilePort : LaptopUpdateSource.DEFAULT_PORT;
        return new LaptopUpdateSource.Endpoint(host.address, port);
    }

    private boolean canInstallAppUpdate() {
        return !AdbUpdateReceiver.held() && !hasManagedAdbUpdates() && canInstallAppUpdateWhileIdle();
    }

    boolean hasManagedAdbUpdates() {
        return Globals.getInstance().mAdbManagedUpdates && connectedLaptopUpdateEndpoint() != null;
    }

    boolean hasAdbUpdateHost(String host) {
        LaptopUpdateSource.Endpoint endpoint = connectedLaptopUpdateEndpoint();
        return endpoint != null && endpoint.host.getHostAddress().equals(host);
    }

    boolean canPrepareAdbUpdate(String host) {
        return hasAdbUpdateHost(host) && canInstallAppUpdateWhileIdle();
    }

    private boolean canInstallAppUpdateWhileIdle() {
        Globals globals = Globals.getInstance();
        // A chooser (including the second gun picker) can own focus while we remain resumed.
        if (!mActivityResumed || isFinishing() || isDestroyed() || !hasWindowFocus()
                || globals.mGameState != Globals.GAME_STATE_NONE
                || globals.mLobbyRoundActive || globals.mWaitingForLobbyRoundEnd
                || mMatchSession.active() || hasCommittedRound() || roundEndReportPending()
                || mGrenadePairingInProgress || mPendingGrenadeID != 0
                || mScanningSecondary || mSecondaryScanPendingPermission
                || mTriggerPairingActive || mCollectingNewWeaponCandidates
                || mWeaponPairingDialog != null || isQrScannerActive() || mPowerupQrScannerActive)
            return false;
        if ((mLocationSettingsDialog != null && mLocationSettingsDialog.isShowing())
                || (mStartWizardDialog != null && mStartWizardDialog.isShowing())
                || (mGameInviteDialog != null && mGameInviteDialog.isShowing()))
            return false;
        boolean silent = mAppUpdates != null && mAppUpdates.canInstallSilently();
        return silent || !eventControlsRestricted()
                && (mEventKiosk == null || "none".equals(mEventKiosk.lockStatus()));
    }

    private static final int NETWORK_TYPE_ENABLED = 1;
    private static final int NETWORK_TYPE_JOINING = 2;
    private static final int NETWORK_TYPE_JOINED = 3;
    private static final int NETWORK_TYPE_SERVING = 4;

    private void setNetworkMenu(int networkMenuType) {
        if (mNetworkPopup == null)
            return;
        mNetworkPopup.getMenu().close();
        mNetworkPopup.getMenu().clear();
        switch (networkMenuType) {
            case NETWORK_TYPE_ENABLED:
                mNetworkPopup.getMenu().add(0, R.id.join_item, 20, R.string.join_button);
                mNetworkPopup.getMenu().add(0, R.id.join_ip_item, 30, R.string.join_ip_button);
                mNetworkPopup.getMenu().add(0, R.id.create_server_item, 40, R.string.create_server_button);
                mNetworkPopup.getMenu().add(0, R.id.player_name_item, 50, getString(R.string.player_name_button, Globals.getInstance().mPlayerName));
                mNetworkPopup.getMenu().add(0, R.id.game_mode_item, 60, R.string.game_mode_toggle_button);
                mNetworkPopup.getMenu().add(0, R.id.disable_network_item, 70, R.string.no_network_button);
                break;
            case NETWORK_TYPE_JOINING:
                mNetworkPopup.getMenu().add(0, R.id.please_wait_item, 1, R.string.please_wait);
                break;
            case NETWORK_TYPE_JOINED:
                mNetworkPopup.getMenu().add(0, R.id.leave_item, 1, R.string.not_ready_button);
                mNetworkPopup.getMenu().add(0, R.id.player_name_item, 50, getString(R.string.player_name_button, Globals.getInstance().mPlayerName));
                break;
            case NETWORK_TYPE_SERVING:
                mNetworkPopup.getMenu().add(0, R.id.cancel_server_item, 1, R.string.cancel_server_button);
                mNetworkPopup.getMenu().add(0, R.id.player_name_item, 50,
                        getString(R.string.player_name_button, Globals.getInstance().mPlayerName));
                if (Globals.getInstance().mGameState == Globals.GAME_STATE_NONE)
                    mNetworkPopup.getMenu().add(0, R.id.game_mode_item, 60,
                            R.string.game_mode_toggle_button);
                break;
        }
    }
//TODDO add presets ?
    @Override
    public boolean onMenuItemClick(MenuItem item) {
        if (AdbUpdateReceiver.held()) return true;
        if (mMatchSession.active()) return true;
        if (eventControlsRestricted()) {mEventKiosk.showOrganizerUnlock();return true;}

            int id = item.getItemId();
            if(id == R.id.disable_network_item) {
                displayAllNetworkingOptions(false);
                mUseNetwork = false;
                mUseHubAutoJoin = false;
                if (mRecoilWifiAutoJoiner != null)
                    mRecoilWifiAutoJoiner.stop();
                if (mUDPListenerService != null)
                    mUDPListenerService.stopListen();
                mUseNetworkingButton.setText(R.string.use_network_button);
                setTeam();
                return true;
            }else if(id == R.id.join_item) {
                if (Globals.getInstance().mPlayerID == 0) {
                    Toast.makeText(getApplicationContext(), getString(R.string.error_select_team), Toast.LENGTH_SHORT).show();
                    return true;
                }
                if (!networkServicesReady()) return true;
                mReady = true;
                setReady();
                mUDPListenerService.joinServer();
                setNetworkMenu(NETWORK_TYPE_JOINING);
                return true;
            }else if (id == R.id.join_ip_item) {
                    if (Globals.getInstance().mPlayerID == 0) {
                        Toast.makeText(getApplicationContext(), getString(R.string.error_select_team), Toast.LENGTH_SHORT).show();
                        return true;
                    }
                    if (!networkServicesReady()) return true;
                    requestServerIP();
                    return true;
            }else if (id == R.id.create_server_item) {
                    if (Globals.getInstance().mPlayerID == 0) {
                        Toast.makeText(getApplicationContext(), getString(R.string.error_select_team), Toast.LENGTH_SHORT).show();
                        return true;
                    }
                    setPhoneHostingEnabled(true);
                    createPeerLobbyIfNeeded();
                    return true;
            }else if (id == R.id.player_name_item) {
                    requestPlayerName();
                    return true;
            }else if(id == R.id.game_mode_item) {
                    showGameModeMenu(mUseNetworkingButton);
                    return true;
            }else if (id == R.id.please_wait_item) {
                    return true;
            }else if (id == R.id.cancel_server_item) {
                    if (!networkServicesReady()) return true;
                    mPeerHostCreationPending = false;
                    mPeerUdpServerStarting = false;
                    // A host does not receive its own SERVERCANCEL message.
                    // End a live local round before tearing down the listener,
                    // otherwise its weapon and timers remain active after peers
                    // have been told that the server disappeared.
                    if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) {
                        endGame();
                    } else {
                        mReady = false;
                        setReady();
                        mIsServer = false;
                        mUDPListenerService.cancelServer();
                        mTcpServer.cancelServer();
                        startGameInviteListening();
                    }
                    setNetworkMenu(NETWORK_TYPE_ENABLED);
                    return true;
            }else if (id == R.id.leave_item) {
                    mReady = false;
                    setReady();
                    setNetworkMenu(NETWORK_TYPE_ENABLED);
                    return true;
            }else if (id == R.id.firing_mode_outdoor_no_cone_item
                    || id == R.id.firing_mode_outdoor_with_cone_item
                    || id == R.id.firing_mode_indoor_no_cone_item) {
                if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE
                        || (id == R.id.firing_mode_outdoor_with_cone_item && !isLocalBoss())) {
                    Toast.makeText(getApplicationContext(), R.string.tournament_rules_locked,
                            Toast.LENGTH_SHORT).show();
                    return true;
                }
                int firingMode = id == R.id.firing_mode_outdoor_with_cone_item
                        ? Globals.FIRING_MODE_OUTDOOR_WITH_CONE
                        : id == R.id.firing_mode_indoor_no_cone_item
                        ? Globals.FIRING_MODE_INDOOR_NO_CONE
                        : Globals.FIRING_MODE_OUTDOOR_NO_CONE;
                selectFiringMode(firingMode);
                return true;
            }else if (id == R.id.game_mode_tournament_item) {
                setBossMode(false);
                return true;
            }else if (id == R.id.game_mode_boss_item) {
                setBossMode(true);
                return true;
            }else if (id == R.id.game_mode_ctf_item) {
                setCaptureTheFlagMode();
                return true;
            }else if (id == R.id.game_mode_infection_item) {
                setInfectionMode();
                return true;
            }else if (id == R.id.game_mode_2teams_item
                    || id == R.id.game_mode_4teams_item
                    || id == R.id.game_mode_ffa_item) {
                int gameMode = id == R.id.game_mode_4teams_item ? Globals.GAME_MODE_4TEAMS
                        : id == R.id.game_mode_ffa_item ? Globals.GAME_MODE_FFA
                        : Globals.GAME_MODE_2TEAMS;
                setClassicGameMode(gameMode);
                return true;
            }else if (id == R.id.game_mode_balanced_qr_item
                    || id == R.id.game_mode_balanced_no_qr_item) {
                setBalancedMode(true, id == R.id.game_mode_balanced_qr_item);
                return true;
            }else {
                return false;
            }

    }

    private boolean canChangeGameModeInLobby() {
        return !eventControlsRestricted() && Globals.getInstance().mGameState == Globals.GAME_STATE_NONE
                && !Globals.getInstance().mLobbyRoundActive
                && (!mReady || mIsServer);
    }

    private boolean canRebalanceTeamsInLobby() {
        Globals globals = Globals.getInstance();
        return mUseNetwork && mReady && mIsServer && mTcpServer != null
                && mTcpServer.isTcpServerReady() && !mLobbyTakeoverPending
                && !hasCommittedRound() && !globals.mLobbyRoundActive
                && globals.mBalancedRandom && globals.mGameMode == Globals.GAME_MODE_2TEAMS;
    }

    private void rebalanceLobbyTeams() {
        if (!canRebalanceTeamsInLobby() || !mTcpServer.rebalanceTeams()) {
            Toast.makeText(this, R.string.rebalance_teams_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        hideQrScanner();
        stopRespawnQrVoiceReminder();
        Toast.makeText(this, R.string.rebalance_teams_requested, Toast.LENGTH_SHORT).show();
        renderLobby();
    }

    private void updatePowerupSettingsButton() {
        if (mPowerupSettingsButton == null)
            return;
        int required = Globals.getInstance().mPowerupQrRequired;
        if (required == 0)
            mPowerupSettingsButton.setText(R.string.powerup_settings_off);
        else
            mPowerupSettingsButton.setText(getString(R.string.powerup_settings_count, required));
        mPowerupSettingsButton.setVisibility(Globals.getInstance().mGameState
                == Globals.GAME_STATE_NONE ? View.VISIBLE : View.GONE);
        mPowerupSettingsButton.setEnabled(canChangeGameModeInLobby());
    }

    private void showPowerupSettingsMenu(View anchor) {
        if (!canChangeGameModeInLobby())
            return;
        PopupMenu popup = new PopupMenu(this, anchor);
        popup.getMenu().add(0, 0, 0, R.string.powerup_settings_choice_off);
        for (int count = PowerupQrProgress.MIN_REQUIRED;
                count <= PowerupQrProgress.MAX_REQUIRED; count++)
            popup.getMenu().add(0, count, count,
                    getString(R.string.powerup_settings_choice_count, count));
        popup.setOnMenuItemClickListener(item -> {
            int selected = item.getItemId();
            if (!canChangeGameModeInLobby()
                    || (selected != 0 && !PowerupQrProgress.isValidRequiredCount(selected)))
                return true;
            Globals.getInstance().mPowerupQrRequired = selected;
            mPowerupQrProgress.reset();
            sharedPreferences.edit().putInt(PREF_POWERUP_QR_REQUIRED, selected).apply();
            updatePowerupSettingsButton();
            updatePowerupScanButton();
            if (mIsServer && mTcpServer != null)
                mTcpServer.sendAllGameInfo(TcpServer.SEND_ALL);
            return true;
        });
        popup.show();
    }

    private void showRespawnModeMenu() {
        if (!canChangeGameModeInLobby()) return;
        new AlertDialog.Builder(this).setTitle(R.string.respawn_mode_title)
                .setSingleChoiceItems(new String[]{getString(R.string.respawn_mode_qr),
                                getString(R.string.respawn_mode_timer)},
                        Globals.getInstance().mRespawnQrEnabled ? 0 : 1, (dialog, which) -> {
                            selectRespawnMode(which == 0);
                            dialog.dismiss();
                        }).setNegativeButton(R.string.cancel, null).show();
    }

    private void selectRespawnMode(boolean qrEnabled) {
        if (!canChangeGameModeInLobby()) return;
        Globals.getInstance().mRespawnQrEnabled = qrEnabled;
        sharedPreferences.edit().putBoolean(PREF_RESPAWN_QR_ENABLED, qrEnabled).apply();
        if (mIsServer && mTcpServer != null) mTcpServer.sendAllGameInfo(TcpServer.SEND_ALL);
        renderLobby();
    }

    private void showGameModeMenu(View anchor) {
        if (!canChangeGameModeInLobby()) {
            Toast.makeText(getApplicationContext(), R.string.tournament_rules_locked,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        PopupMenu popup = new PopupMenu(FullscreenActivity.this,
                anchor == null ? mUseNetworkingButton : anchor);
        MenuInflater inflater = popup.getMenuInflater();
        inflater.inflate(R.menu.game_mode_menu, popup.getMenu());
        Globals globals = Globals.getInstance();
        int selectedMode = globals.mBossMode ? R.id.game_mode_boss_item
                : globals.mCaptureTheFlag ? R.id.game_mode_ctf_item
                : globals.mInfectionMode ? R.id.game_mode_infection_item
                : globals.mBalancedRandom ? globals.mBalancedRequireQr
                        ? R.id.game_mode_balanced_qr_item : R.id.game_mode_balanced_no_qr_item
                : globals.mTournamentMode ? R.id.game_mode_tournament_item
                : globals.mGameMode == Globals.GAME_MODE_FFA ? R.id.game_mode_ffa_item
                : globals.mGameMode == Globals.GAME_MODE_4TEAMS ? R.id.game_mode_4teams_item
                : R.id.game_mode_2teams_item;
        popup.getMenu().findItem(selectedMode).setChecked(true);
        popup.setOnMenuItemClickListener(FullscreenActivity.this);
        popup.show();
    }

    private void setBalancedMode(boolean enabled, boolean requireQr) {
        Globals globals = Globals.getInstance();
        if (Globals.TOURNAMENT_RULES_REQUIRED) {
            enabled = false;
            requireQr = false;
        }
        if (!canChangeGameModeInLobby() || hasCommittedRound())
            return;
        if (enabled && mReady && mIsServer) {
            if (mTcpServer == null || !mTcpServer.setBalancedGameMode(requireQr))
                return;
        } else if (enabled && !globals.mBalancedRandom) {
            if (globals.mTournamentMode) {
                globals.mBossMode = globals.mCaptureTheFlag = globals.mInfectionMode = false;
                globals.mBossHunterCount = -1;
                globals.resetInfectedPlayers();
                globals.clearBalancedAssignments();
                globals.applyTournamentRules();
            } else globals.applyClassicRules(Globals.GAME_MODE_2TEAMS);
        }
        boolean changed = globals.mBalancedRandom != enabled || globals.mBalancedRequireQr != requireQr;
        globals.mBalancedRandom = enabled;
        globals.mBalancedRequireQr = requireQr;
        if (!enabled) globals.clearBalancedAssignments();
        else if (changed) {
            globals.mBalancedGamePrepared = false;
            globals.setBalancedAssignments(globals.mBalancedTeams, Collections.emptySet());
        }
        if (sharedPreferences != null)
            sharedPreferences.edit().putBoolean(PREF_BALANCED_MODE, enabled)
                    .putBoolean(PREF_BALANCED_QR, requireQr)
                    .putBoolean(PREF_TOURNAMENT_MODE, globals.mTournamentMode)
                    .putBoolean(PREF_BOSS_MODE, false).putBoolean(PREF_CTF_MODE, false)
                    .putBoolean(PREF_INFECTION_MODE, false)
                    .putInt(PREF_GAME_MODE, Globals.GAME_MODE_2TEAMS).apply();
        mBossWeaponInitialized = false;
        applyBossWeaponRole();
        updateGameModeDisplay();
        displayCurrentTeam();
        updatePlayerSettings();
        renderLobby();
        updateTeamAssignmentScanButton();
    }

    private boolean bossRosterReady() {
        Globals globals = Globals.getInstance();
        if (!globals.mBossMode)
            return true;
        if (globals.mPlayerID == Globals.BOSS_PLAYER_ID)
            return Globals.getPlayerCount() >= 2;
        Globals.getmTeamIPMapSemaphore();
        try {
            return globals.mTeamIPMap.containsKey(Globals.BOSS_PLAYER_ID)
                    && !globals.mTeamIPMap.isEmpty();
        } finally {
            globals.mTeamIPMapSemaphore.release();
        }
    }

    private boolean infectionRosterReady() {
        Globals globals = Globals.getInstance();
        if (!globals.mInfectionMode)
            return true;
        if (globals.mPlayerID == 1)
            return Globals.getPlayerCount() >= 2;
        Globals.getmTeamIPMapSemaphore();
        try {
            return globals.mTeamIPMap.containsKey((byte) 1)
                    && !globals.mTeamIPMap.isEmpty();
        } finally {
            globals.mTeamIPMapSemaphore.release();
        }
    }

    private boolean isLocalBoss() {
        Globals globals = Globals.getInstance();
        return globals.mBossMode && globals.mPlayerID == Globals.BOSS_PLAYER_ID;
    }

    private boolean isDualGunMode() {
        return isLocalBoss() && !mSecondaryDeviceAddress.isEmpty();
    }

    private void updateSecondGunControls() {
        updateBatteryDisplay();
        boolean localBoss = isLocalBoss();
        boolean dualGunMode = isDualGunMode();
        if (mBossAmmoRow != null)
            mBossAmmoRow.setVisibility(dualGunMode ? View.VISIBLE : View.GONE);
        int standardVisibility = dualGunMode ? View.INVISIBLE : View.VISIBLE;
        if (mShotsRemainingLabelTV != null)
            mShotsRemainingLabelTV.setVisibility(standardVisibility);
        if (mShotsRemainingTV != null)
            mShotsRemainingTV.setVisibility(dualGunMode ? View.INVISIBLE
                    : mReloading == RELOADING_STATE_STARTED
                    || mReloading == RELOADING_STATE_ROUND_START
                    || mReloading == RELOADING_STATE_FINISHING ? View.INVISIBLE : View.VISIBLE);
        if (mReloadBar != null)
            mReloadBar.setVisibility(!dualGunMode && (mReloading == RELOADING_STATE_STARTED
                    || mReloading == RELOADING_STATE_ROUND_START
                    || mReloading == RELOADING_STATE_FINISHING) ? View.VISIBLE : View.GONE);
        if (mRecoilLabelTV != null)
            mRecoilLabelTV.setVisibility(standardVisibility);
        if (mRecoilModeTV != null)
            mRecoilModeTV.setVisibility(standardVisibility);
        View shotModeLabel = findViewById(R.id.shot_mode_label_tv);
        if (shotModeLabel != null)
            shotModeLabel.setVisibility(standardVisibility);
        if (mShotModeTV != null)
            mShotModeTV.setVisibility(standardVisibility);
        if (mBossPrimaryShotsTV != null)
            mBossPrimaryShotsTV.setText(!mCommunicating ? "--"
                    : mReloading == RELOADING_STATE_STARTED
                    || mReloading == RELOADING_STATE_ROUND_START
                    || mReloading == RELOADING_STATE_FINISHING ? "..."
                    : String.valueOf(mLastShotCount & 0xff));
        if (mSecondGunButton != null) {
            mSecondGunButton.setVisibility(localBoss && mCommunicating
                    && Globals.getInstance().mGameState == Globals.GAME_STATE_NONE
                    ? View.VISIBLE : View.GONE);
            mSecondGunButton.setEnabled(!mScanning && !mScanningSecondary);
            mSecondGunButton.setText(R.string.second_gun_button);
        }
        if (mSecondGunStatusTV != null) {
            mSecondGunStatusTV.setText(!mSecondaryCommunicating ? "--"
                    : mSecondaryReloading == RELOADING_STATE_STARTED
                    || mSecondaryReloading == RELOADING_STATE_ROUND_START
                    || mSecondaryReloading == RELOADING_STATE_FINISHING ? "..."
                    : String.valueOf(mSecondaryLastShotCount & 0xff));
        }
        if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
            updatePlayingHudLayout(true);
    }

    /** Apply the locked hunter weapon or initialize a newly selected boss in automatic mode. */
    private void applyBossWeaponRole() {
        boolean localBoss = isLocalBoss();
        if (localBoss && !mBossWeaponInitialized)
            mCurrentShotMode = Globals.SHOT_MODE_FULL_AUTO;
        else if (!localBoss && Globals.getInstance().mTournamentMode)
            mCurrentShotMode = Globals.SHOT_MODE_SINGLE;
        mBossWeaponInitialized = localBoss;
        if (mFiringModeButton != null)
            mFiringModeButton.setEnabled(true);
        updateSecondGunControls();
        if (localBoss && mCommunicating && !mSecondaryDeviceAddress.isEmpty())
            setupSecondaryBLEServiceConnection();
        else if (!localBoss && mSecondaryBLEServiceBound)
            resetSecondaryBluetoothServices();
    }

    private void selectFiringMode(int firingMode) {
        Globals.getInstance().mCurrentFiringMode = firingMode;
        getFiringMode();
        setShotMode(mCurrentShotMode);
        sharedPreferences.edit().putInt(PREF_FIRING_MODE,
                Globals.getInstance().mCurrentFiringMode).apply();
    }

    private void maybeShowStartWizard() {
        if (mStartWizardShown || !mActivityResumed || !mCommunicating || mReady
                || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE
                || isFinishing() || isDestroyed())
            return;
        mStartWizardShown = true;
        // Both explicit wizard paths use networking. "Skip setup" remains
        // the way to retain the existing local/offline configuration.
        mWizardUsesHub = true;
        mWizardStartsPhoneHub = false;
        mWizardIndoor = Globals.getInstance().mCurrentFiringMode
                == Globals.FIRING_MODE_INDOOR_NO_CONE;
        mWizardBoss = Globals.getInstance().mBossMode;
        showStartWizardStep(0);
    }

    private void showStartWizardStep(int step) {
        if (isFinishing() || isDestroyed())
            return;
        final CharSequence[] choices;
        final int title;
        final int selected;
        if (step == 0) {
            title = R.string.start_wizard_hub_title;
            choices = new CharSequence[] {getString(R.string.start_wizard_hub_yes),
                    getString(R.string.start_wizard_hub_no)};
            selected = mWizardStartsPhoneHub ? 0 : 1;
        } else if (step == 1) {
            title = R.string.start_wizard_range_title;
            choices = new CharSequence[] {getString(R.string.start_wizard_outdoor),
                    getString(R.string.start_wizard_indoor)};
            selected = mWizardIndoor ? 1 : 0;
        } else {
            title = mWizardUsesHub ? R.string.start_wizard_mode_title
                    : R.string.start_wizard_mode_no_hub_title;
            choices = mWizardUsesHub
                    ? new CharSequence[] {getString(R.string.game_mode_tournament_2teams),
                            getString(R.string.game_mode_boss)}
                    : new CharSequence[] {getString(R.string.game_mode_tournament_2teams)};
            selected = mWizardUsesHub && mWizardBoss ? 1 : 0;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(this,
                R.style.Theme_AppCompat_DayNight_Dialog_Alert)
                .setTitle(title)
                .setSingleChoiceItems(choices, selected, (dialog, which) -> {
                    if (step == 0) {
                        mWizardUsesHub = true;
                        mWizardStartsPhoneHub = which == 0;
                    }
                    else if (step == 1) mWizardIndoor = which == 1;
                    else mWizardBoss = which == 1;
                })
                .setPositiveButton(step == 2 ? R.string.start_wizard_finish
                        : R.string.start_wizard_next, (dialog, which) -> {
                    if (step == 2) finishStartWizard();
                    else showStartWizardStep(step + 1);
                })
                .setNegativeButton(step == 0 ? R.string.start_wizard_skip
                        : R.string.start_wizard_back, (dialog, which) -> {
                    if (step > 0) showStartWizardStep(step - 1);
                })
                .setCancelable(false);
        if (step > 0)
            builder.setNeutralButton(R.string.start_wizard_skip, null);
        AlertDialog dialog = builder.create();
        mStartWizardDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (mStartWizardDialog == dialog)
                mStartWizardDialog = null;
        });
        dialog.show();
    }

    private void finishStartWizard() {
        if (mReady || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
            return;
        mUseNetwork = mWizardUsesHub;
        mPhoneHubMode = mUseNetwork && mWizardStartsPhoneHub;
        mUseHubAutoJoin = mUseNetwork && !mPhoneHubMode;
        if (!mUseNetwork) {
            if (mGameInviteDialog != null)
                dismissGameInvite(mGameInviteDialog, mPendingGameInviteID, true);
            if (mUDPListenerService != null)
                mUDPListenerService.stopListen();
        } else {
            startGameInviteListening();
        }
        if (mUseHubAutoJoin && mRecoilWifiAutoJoiner != null)
            mRecoilWifiAutoJoiner.scanAndJoinNow();
        else if (mRecoilWifiAutoJoiner != null)
            mRecoilWifiAutoJoiner.stop();
        mUseNetworkingButton.setText(mUseNetwork ? R.string.network_menu_button
                : R.string.use_network_button);
        displayAllNetworkingOptions(mUseNetwork);
        setNetworkMenu(NETWORK_TYPE_ENABLED);
        setBossMode(mUseNetwork && mWizardBoss);
        selectFiringMode(mWizardIndoor ? Globals.FIRING_MODE_INDOOR_NO_CONE
                : Globals.FIRING_MODE_OUTDOOR_NO_CONE);
        displayCurrentTeam();
        AlertDialog dialog = new AlertDialog.Builder(this,
                R.style.Theme_AppCompat_DayNight_Dialog_Alert)
                .setTitle(R.string.start_wizard_ready_title)
                .setMessage(mPhoneHubMode ? R.string.start_wizard_ready_phone_hub
                        : mUseNetwork ? R.string.start_wizard_ready_hub
                        : R.string.start_wizard_ready_local)
                .setPositiveButton(mPhoneHubMode ? R.string.open_hotspot_settings
                        : R.string.ok, mPhoneHubMode
                        ? (ignored, which) -> openPhoneHotspotSettings() : null)
                .create();
        mStartWizardDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (mStartWizardDialog == dialog)
                mStartWizardDialog = null;
        });
        dialog.show();
    }

    private void setBossMode(boolean enabled) {
        Globals globals = Globals.getInstance();
        if (globals.mGameState != Globals.GAME_STATE_NONE || mReady && !mIsServer) {
            Toast.makeText(getApplicationContext(), R.string.tournament_rules_locked,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        if (mReady && mIsServer) {
            if (mTcpServer == null || !mTcpServer.setBossMode(enabled)) {
                Toast.makeText(getApplicationContext(), R.string.tournament_rules_locked,
                        Toast.LENGTH_SHORT).show();
                return;
            }
        } else {
            globals.mBossMode = enabled;
            globals.mCaptureTheFlag = false;
            globals.mInfectionMode = false;
            globals.mBossHunterCount = -1;
            globals.mBalancedRandom = false;
            globals.clearBalancedAssignments();
            globals.applyTournamentRules();
        }
        sharedPreferences.edit().putBoolean(PREF_BOSS_MODE, enabled)
                .putBoolean(PREF_CTF_MODE, false)
                .putBoolean(PREF_INFECTION_MODE, false)
                .putBoolean(PREF_TOURNAMENT_MODE, true)
                .putInt(PREF_GAME_MODE, Globals.GAME_MODE_2TEAMS)
                .putBoolean(PREF_BALANCED_MODE, false).apply();
        mBossWeaponInitialized = false;
        applyBossWeaponRole();
        updateGameModeDisplay();
        displayCurrentTeam();
        updatePlayerSettings();
    }

    private void setCaptureTheFlagMode() {
        Globals globals = Globals.getInstance();
        if (!canChangeGameModeInLobby()) {
            Toast.makeText(this, R.string.tournament_rules_locked, Toast.LENGTH_SHORT).show();
            return;
        }
        if (mReady && mIsServer) {
            if (mTcpServer == null || !mTcpServer.setCaptureTheFlagMode()) {
                Toast.makeText(this, R.string.tournament_rules_locked, Toast.LENGTH_SHORT).show();
                return;
            }
        } else {
            globals.mBossMode = false;
            globals.mCaptureTheFlag = true;
            globals.mInfectionMode = false;
            globals.mBalancedRandom = false;
            globals.clearBalancedAssignments();
            globals.applyTournamentRules();
        }
        sharedPreferences.edit().putBoolean(PREF_BOSS_MODE, false)
                .putBoolean(PREF_CTF_MODE, true)
                .putBoolean(PREF_INFECTION_MODE, false)
                .putBoolean(PREF_TOURNAMENT_MODE, true)
                .putInt(PREF_GAME_MODE, Globals.GAME_MODE_2TEAMS)
                .putBoolean(PREF_BALANCED_MODE, false).apply();
        mBossWeaponInitialized = false;
        applyBossWeaponRole();
        updateGameModeDisplay();
        displayCurrentTeam();
        updatePlayerSettings();
    }

    private void setInfectionMode() {
        Globals globals = Globals.getInstance();
        if (!canChangeGameModeInLobby()) {
            Toast.makeText(this, R.string.tournament_rules_locked, Toast.LENGTH_SHORT).show();
            return;
        }
        if (mReady && mIsServer) {
            if (mTcpServer == null || !mTcpServer.setInfectionMode()) {
                Toast.makeText(this, R.string.tournament_rules_locked, Toast.LENGTH_SHORT).show();
                return;
            }
        } else {
            globals.mBossMode = false;
            globals.mCaptureTheFlag = false;
            globals.mInfectionMode = true;
            globals.mBalancedRandom = false;
            globals.clearBalancedAssignments();
            globals.resetInfectedPlayers();
            globals.applyTournamentRules();
        }
        globals.applyInfectionGameLimits();
        sharedPreferences.edit().putBoolean(PREF_BOSS_MODE, false)
                .putBoolean(PREF_CTF_MODE, false)
                .putBoolean(PREF_INFECTION_MODE, true)
                .putBoolean(PREF_TOURNAMENT_MODE, true)
                .putInt(PREF_GAME_MODE, Globals.GAME_MODE_2TEAMS)
                .putBoolean(PREF_BALANCED_MODE, false).apply();
        mBossWeaponInitialized = false;
        updateGameModeDisplay();
        displayCurrentTeam();
        updatePlayerSettings();
    }

    private void setClassicGameMode(int gameMode) {
        Globals globals = Globals.getInstance();
        if (!Globals.isValidGameMode(gameMode) || !canChangeGameModeInLobby()) {
            Toast.makeText(getApplicationContext(), R.string.tournament_rules_locked,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        if (mReady && mIsServer) {
            if (mTcpServer == null || !mTcpServer.setClassicGameMode(gameMode)) {
                Toast.makeText(getApplicationContext(), R.string.tournament_rules_locked,
                        Toast.LENGTH_SHORT).show();
                return;
            }
        } else {
            globals.applyClassicRules(gameMode);
        }
        sharedPreferences.edit().putBoolean(PREF_TOURNAMENT_MODE, false)
                .putBoolean(PREF_BOSS_MODE, false)
                .putBoolean(PREF_CTF_MODE, false)
                .putBoolean(PREF_INFECTION_MODE, false)
                .putBoolean(PREF_BALANCED_MODE, false)
                .putInt(PREF_GAME_MODE, gameMode).apply();
        mBossWeaponInitialized = false;
        applyBossWeaponRole();
        updateGameModeDisplay();
        displayCurrentTeam();
        updatePlayerSettings();
    }

    private void getFiringMode() {
        int firingMode = resolveFiringMode();
        switch (firingMode) {
            case Globals.FIRING_MODE_OUTDOOR_NO_CONE:
                mFiringModeButton.setText(R.string.firing_mode_outdoor_no_cone);
                return;
            case Globals.FIRING_MODE_OUTDOOR_WITH_CONE:
                mFiringModeButton.setText(R.string.firing_mode_outdoor_with_cone);
                return;
            case Globals.FIRING_MODE_INDOOR_NO_CONE:
                mFiringModeButton.setText(R.string.firing_mode_indoor_no_cone);
        }
    }

    private int resolveFiringMode() {
        Globals globals = Globals.getInstance();
        int firingMode = Globals.resolveFiringMode(globals.mCurrentFiringMode,
                globals.mTournamentMode, isLocalBoss());
        globals.mCurrentFiringMode = firingMode;
        return firingMode;
    }

    private void requestPlayerName() {
        if (eventControlsRestricted()) return;
        if (mUseNetwork && Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) {
            Toast.makeText(this, R.string.balanced_lobby_locked, Toast.LENGTH_SHORT).show();
            return;
        }
        LayoutInflater li = LayoutInflater.from(getApplicationContext());
        View view = li.inflate(R.layout.player_name_dialog, null);

        AlertDialog.Builder alertDialogBuilder = new AlertDialog.Builder(this, R.style.Theme_AppCompat_DayNight_Dialog_Alert);
        alertDialogBuilder.setView(view);

        final EditText playerNameET = view.findViewById(R.id.player_name_et);
        playerNameET.setText(Globals.getInstance().mPlayerName);

        alertDialogBuilder
                .setCancelable(false)
                .setPositiveButton(R.string.ok,
                        (dialog, id) -> {
                            if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
                                return;
                            Globals.getInstance().mPlayerName = playerNameET.getText().toString();
                            SharedPreferences.Editor editor = sharedPreferences.edit();
                            editor.putString(PREF_PLAYER_NAME, Globals.getInstance().mPlayerName);
                            editor.apply();
                            mPlayerNameTV.setText(Globals.getInstance().mPlayerName);
                            publishPlayerNameChange();
                            dialog.dismiss();
                        })
                .setNegativeButton(R.string.cancel,
                        (dialog, id) -> dialog.cancel());
        AlertDialog alertDialog = alertDialogBuilder.create();
        alertDialog.show();
    }

    // A peer host does not have a connected TcpClient. Publish its changed name
    // through the server's lobby snapshot so every joined player sees it.
    void publishPlayerNameChange() {
        if (!mReady) {
            displayAllNetworkingOptions(true);
            setNetworkMenu(NETWORK_TYPE_ENABLED);
            return;
        }
        if (mIsServer) {
            if (mTcpServer != null)
                mTcpServer.sendAllGameInfo(TcpServer.SEND_ALL);
            return;
        }
        if (mTcpClient != null)
            mTcpClient.sendPlayerNameChange();
    }

    private void requestServerIP() {
        if (mMatchSession.active()) return;
        LayoutInflater li = LayoutInflater.from(getApplicationContext());
        View view = li.inflate(R.layout.server_ip_dialog, null);

        AlertDialog.Builder alertDialogBuilder = new AlertDialog.Builder(this, R.style.Theme_AppCompat_DayNight_Dialog_Alert);
        alertDialogBuilder.setView(view);

        final EditText serverIPET = view.findViewById(R.id.server_ip_et);
        String ip;
        if (Globals.getInstance().mServerIP != null)
            ip = Globals.getInstance().mServerIP.toString();
        else
            ip = Globals.getIPAddressStr(getApplicationContext());
        if (ip.startsWith("/"))
            ip = ip.substring(1);
        serverIPET.setText(ip);

        alertDialogBuilder
                .setCancelable(false)
                .setPositiveButton(R.string.ok,
                        (dialog, id) -> {
                            if (mUDPListenerService == null) {
                                dialog.dismiss();
                                return;
                            }
                            leaveSharedLobby();
                            mUseNetwork = true;
                            mIsServer = true; // This tricks the setReady function into not searching for a server
                            mReady = true;
                            setReady();
                            mIsServer = false;
                            mUDPListenerService.joinServer(serverIPET.getText().toString());
                            setNetworkMenu(NETWORK_TYPE_JOINING);
                            dialog.dismiss();
                        })
                .setNegativeButton(R.string.cancel,
                        (dialog, id) -> dialog.cancel());
        AlertDialog alertDialog = alertDialogBuilder.create();
        alertDialog.show();
    }
    private void requestGameLimit() {
        LayoutInflater li = LayoutInflater.from(getApplicationContext());
        View view = li.inflate(R.layout.game_limit_dialog, null);

        AlertDialog.Builder alertDialogBuilder = new AlertDialog.Builder(this, R.style.Theme_AppCompat_DayNight_Dialog_Alert);
        alertDialogBuilder.setView(view);

        final EditText gameLimitET = view.findViewById(R.id.game_limit_et);
        final Switch gameUnlimitedSwitch = view.findViewById(R.id.game_unlimited_switch);
        final RadioButton gameLimitTime = view.findViewById(R.id.game_limit_time_radio);
        gameLimitTime.setChecked(true);
        final RadioButton gameLimitLives = view.findViewById(R.id.game_limit_lives_radio);
        gameLimitLives.setChecked(false);
        final RadioButton gameLimitScore = view.findViewById(R.id.game_limit_score_radio);
        gameLimitScore.setChecked(false);
        if (mUseNetwork)
            gameLimitScore.setVisibility(View.VISIBLE);
        else
            gameLimitScore.setVisibility(View.GONE);
        gameLimitTime.setOnClickListener((v -> {
            gameLimitTime.setChecked(true);
            gameLimitLives.setChecked(false);
            gameLimitScore.setChecked(false);
        }));
        gameLimitLives.setOnClickListener((v -> {
            gameLimitTime.setChecked(false);
            gameLimitLives.setChecked(true);
            gameLimitScore.setChecked(false);
        }));
        gameLimitScore.setOnClickListener((v -> {
            gameLimitTime.setChecked(false);
            gameLimitLives.setChecked(false);
            gameLimitScore.setChecked(true);
        }));
        View.OnClickListener updateLimitControls = ignored -> {
            boolean enabled = !gameUnlimitedSwitch.isChecked();
            gameLimitET.setEnabled(enabled);
            gameLimitTime.setEnabled(enabled);
            gameLimitLives.setEnabled(enabled);
            gameLimitScore.setEnabled(enabled);
        };
        gameUnlimitedSwitch.setChecked(Globals.getInstance().mGameLimit == Globals.GAME_LIMIT_NONE);
        gameUnlimitedSwitch.setOnClickListener(updateLimitControls);
        updateLimitControls.onClick(gameUnlimitedSwitch);

        alertDialogBuilder
                .setCancelable(false)
                .setPositiveButton(R.string.ok,
                        (dialog, id) -> {
                            if (gameUnlimitedSwitch.isChecked()) {
                                Globals.getInstance().clearGameLimits();
                                setGameLimit();
                                dialog.dismiss();
                                return;
                            }
                            if (gameLimitET.getText().toString().isEmpty()) {
                                dialog.dismiss();
                                return;
                            }
                            Integer limit;
                            try {
                                limit = Integer.parseInt(gameLimitET.getText().toString());
                            } catch (Exception ignored) {
                                dialog.dismiss();
                                return;
                            }
                            if (!Globals.isValidGameLimit(limit)) {
                                Toast.makeText(getApplicationContext(), getString(R.string.error_limit_too_high), Toast.LENGTH_SHORT).show();
                                dialog.dismiss();
                                return;
                            }
                            if (gameLimitTime.isChecked()) {
                                if (limit > 0)
                                    Globals.getInstance().mGameLimit |= Globals.GAME_LIMIT_TIME;
                                else
                                    Globals.getInstance().mGameLimit &= ~Globals.GAME_LIMIT_TIME;
                                Globals.getInstance().mTimeLimit = limit;
                            } else if (gameLimitLives.isChecked()) {
                                if (limit > 0)
                                    Globals.getInstance().mGameLimit |= Globals.GAME_LIMIT_LIVES;
                                else
                                    Globals.getInstance().mGameLimit &= ~Globals.GAME_LIMIT_LIVES;
                                Globals.getInstance().mLivesLimit = limit;
                            } else {
                                if (limit > 0)
                                    Globals.getInstance().mGameLimit |= Globals.GAME_LIMIT_SCORE;
                                else
                                    Globals.getInstance().mGameLimit &= ~Globals.GAME_LIMIT_SCORE;
                                Globals.getInstance().mScoreLimit = limit;
                            }
                            setGameLimit();
                            dialog.dismiss();
                        })
                .setNegativeButton(R.string.cancel,
                        (dialog, id) -> dialog.cancel());
        AlertDialog alertDialog = alertDialogBuilder.create();
        alertDialog.show();
    }

    private void setGameLimit() {
        boolean roundInProgress = Globals.getInstance().mGameState != Globals.GAME_STATE_NONE;
        // The HUD stores remaining lives in limited games and deaths otherwise.
        // Preserve deaths before changing that interpretation or the life budget.
        int deaths = mHasLivesLimit ? Math.max(0, mLives - mEliminationCount)
                : Math.max(0, mEliminationCount);
        if ((Globals.getInstance().mGameLimit & Globals.GAME_LIMIT_TIME) != 0) {
            mGameCountDownTV.setVisibility(View.VISIBLE);
            String display = String.format(Locale.getDefault(),"%02d:00", Globals.getInstance().mTimeLimit);
            mGameCountDownTV.setText(display);
            mGameTimer.setVisibility(View.GONE);
        } else {
            mGameCountDownTV.setVisibility(View.GONE);
            mGameTimer.setVisibility(View.VISIBLE);
        }
        TextView eliminationLabel = findViewById(R.id.eliminations_count_label_tv);
        mLives = (Globals.getInstance().mGameLimit & Globals.GAME_LIMIT_LIVES) != 0
                ? Globals.getInstance().mLivesLimit : 0;
        if (Globals.getInstance().mOverrideLives)
            mLives = Globals.getInstance().mOverrideLivesVal;
        mHasLivesLimit = mLives > 0;
        if (roundInProgress)
            mEliminationCount = mHasLivesLimit ? Math.max(0, mLives - deaths) : deaths;
        eliminationLabel.setText(mHasLivesLimit ? R.string.lives_count_label : R.string.eliminations_count_label);
        int displayedCount = !roundInProgress && mHasLivesLimit ? mLives : mEliminationCount;
        mEliminationCountTV.setText(getString(R.string.integer, displayedCount));
        if (Globals.getInstance().mCaptureTheFlag) {
            mScoreLabelTV.setText(R.string.score_label);
            mTeamScoreLabelTV.setText((Globals.getInstance().mGameLimit
                    & Globals.GAME_LIMIT_SCORE) != 0
                    ? getString(R.string.ctf_capture_limit_label,
                    Globals.getInstance().mScoreLimit)
                    : getString(R.string.ctf_captures_label));
        } else if ((Globals.getInstance().mGameLimit & Globals.GAME_LIMIT_SCORE) != 0) {
            mScoreLabelTV.setText(getString(R.string.score_limit_label, Globals.getInstance().mScoreLimit));
            mTeamScoreLabelTV.setText(getString(R.string.team_score_limit_label, Globals.getInstance().mScoreLimit));
        } else {
            mScoreLabelTV.setText(R.string.score_label);
            mTeamScoreLabelTV.setText(R.string.team_score_label);
        }
        SharedPreferences.Editor editor = sharedPreferences.edit();
        editor.putInt(PREF_LIMIT_TIME, Globals.getInstance().mTimeLimit);
        editor.putInt(PREF_LIMIT_SCORE, Globals.getInstance().mScoreLimit);
        editor.putInt(PREF_LIMIT_LIVES, Globals.getInstance().mLivesLimit);
        editor.apply();
        if (roundInProgress && mHasLivesLimit && mEliminationCount == 0)
            finishOutOfLives();
    }

    /** Keeps the compact hosting roster in the bottom-center HUD up to date. */
    private void updateNetworkRosterDisplay() {
        if (mNetworkPlayerCountTV != null) {
            int playerCount = Globals.getPlayerCount();
            if (playerCount == 1)
                mNetworkPlayerCountTV.setText(R.string.network_player_1count);
            else
                mNetworkPlayerCountTV.setText(getString(R.string.network_player_count, playerCount));
            mNetworkPlayerCountTV.setVisibility(View.VISIBLE);
        }
        updateGameModeDisplay();
    }

    /**
     * A peer host needs the game roster at a glance.  The bottom-center slot is
     * between the local deaths and kills counters, so it can show every team
     * without displacing either counter.  Clients retain the normal game-mode
     * display there.
     */
    private void updateGameModeDisplay() {
        if (mGameModeTV == null || mGameModeLabelTV == null)
            return;

        Globals globals = Globals.getInstance();
        if (globals.mBalancedRandom && mUseNetwork && !globals.mBalancedTeams.isEmpty()) {
            int[] counts = globals.getNetworkTeamPlayerCounts();
            mGameModeLabelTV.setText(!globals.mBalancedGamePrepared
                    ? getString(R.string.balanced_waiting_for_start) : globals.mBalancedRequireQr
                    ? getString(R.string.balanced_waiting,
                    globals.calcNetworkTeam(globals.mPlayerID), globals.mBalancedCheckedIn.size(),
                    globals.mBalancedTeams.size()) : getString(globals.mHostAssignedTeams ? R.string.event_assigned_teams : R.string.game_mode_balanced_no_qr));
            mGameModeTV.setTextSize(TypedValue.COMPLEX_UNIT_SP, TEAM_ROSTER_TEXT_SIZE_SP);
            mGameModeTV.setText(getString(R.string.team_player_count_2, counts[0], counts[1]));
            return;
        }
        if (mUseNetwork && mIsServer
                && (globals.mGameMode == Globals.GAME_MODE_2TEAMS
                || globals.mGameMode == Globals.GAME_MODE_4TEAMS)) {
            int[] teamCounts = globals.getNetworkTeamPlayerCounts();
            mGameModeLabelTV.setText(globals.mBossMode ? R.string.game_mode_boss
                    : globals.mCaptureTheFlag ? R.string.game_mode_ctf
                    : globals.mInfectionMode ? R.string.game_mode_infection
                    : R.string.team_player_count_label);
            mGameModeTV.setTextSize(TypedValue.COMPLEX_UNIT_SP, TEAM_ROSTER_TEXT_SIZE_SP);
            if (teamCounts.length == 4) {
                mGameModeTV.setText(getString(R.string.team_player_count_4, teamCounts[0],
                        teamCounts[1], teamCounts[2], teamCounts[3]));
            } else {
                mGameModeTV.setText(getString(R.string.team_player_count_2, teamCounts[0],
                        teamCounts[1]));
            }
            return;
        }

        mGameModeLabelTV.setText(R.string.game_mode_label);
        mGameModeTV.setTextSize(TypedValue.COMPLEX_UNIT_SP,
                globals.mBalancedRandom ? TEAM_ROSTER_TEXT_SIZE_SP : GAME_MODE_TEXT_SIZE_SP);
        if (globals.mBalancedRandom) {
            mGameModeTV.setText(globals.mBalancedRequireQr ? R.string.game_mode_balanced_qr
                    : R.string.game_mode_balanced_no_qr);
        } else if (globals.mBossMode) {
            mGameModeTV.setText(R.string.game_mode_boss);
        } else if (globals.mCaptureTheFlag) {
            mGameModeTV.setText(R.string.game_mode_ctf);
        } else if (globals.mInfectionMode) {
            mGameModeTV.setText(R.string.game_mode_infection);
        } else if (globals.mTournamentMode) {
            mGameModeTV.setText(R.string.game_mode_tournament_2teams);
        } else if (globals.mGameMode == Globals.GAME_MODE_2TEAMS) {
            mGameModeTV.setText(R.string.game_mode_2teams);
        } else if (globals.mGameMode == Globals.GAME_MODE_4TEAMS) {
            mGameModeTV.setText(R.string.game_mode_4teams);
        } else {
            mGameModeTV.setText(R.string.game_mode_ffa);
        }
    }

    private void setReady() { setReady(true); }

    private void setReady(boolean sendPlayerLeft) {
        setReady(sendPlayerLeft, false);
    }

    private void setReady(boolean sendPlayerLeft, boolean preserveBalancedTeams) {
        if (mReady) {
            if (mUseNetwork) {
                mServerIPTV.setVisibility(View.VISIBLE);
                mServerIPTV.setText(R.string.server_status_searching);
            }
            mTeamMinusButton.setVisibility(View.INVISIBLE);
            mTeamPlusButton.setVisibility(View.INVISIBLE);
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            mGameLimitButton.setVisibility(View.GONE);
        } else {
            mJoinedFromGameInvite = false;
            mLobbyJoined = false;
            mLobbySearchStartedAt = SystemClock.elapsedRealtime();
            mLobbyTakeoverPending = false;
            Globals globals = Globals.getInstance();
            if (!(preserveBalancedTeams && globals.mBalancedRandom)) {
                int savedMode = readIntPreference(sharedPreferences, PREF_GAME_MODE,
                        Globals.GAME_MODE_2TEAMS);
                if (!Globals.isValidGameMode(savedMode))
                    savedMode = Globals.GAME_MODE_2TEAMS;
                globals.mTournamentMode = readBooleanPreference(sharedPreferences,
                        PREF_TOURNAMENT_MODE, true);
                globals.mBossMode = globals.mTournamentMode
                        && readBooleanPreference(sharedPreferences, PREF_BOSS_MODE, false);
                globals.mCaptureTheFlag = globals.mTournamentMode && !globals.mBossMode
                        && readBooleanPreference(sharedPreferences, PREF_CTF_MODE, false);
                globals.mInfectionMode = globals.mTournamentMode && !globals.mBossMode
                        && !globals.mCaptureTheFlag
                        && readBooleanPreference(sharedPreferences, PREF_INFECTION_MODE, false);
                globals.resetInfectedPlayers();
                globals.mBossHunterCount = -1;
                if (globals.mTournamentMode)
                    globals.applyTournamentRules();
                else
                    globals.applyClassicRules(savedMode);
                globals.mBalancedRandom = !globals.mBossMode && !globals.mCaptureTheFlag && !globals.mInfectionMode
                        && globals.mGameMode == Globals.GAME_MODE_2TEAMS
                        && readBooleanPreference(sharedPreferences, PREF_BALANCED_MODE, false);
                globals.mBalancedRequireQr = readBooleanPreference(sharedPreferences, PREF_BALANCED_QR, true);
                globals.clearBalancedAssignments();
                int savedPowerupCount = readIntPreference(sharedPreferences,
                        PREF_POWERUP_QR_REQUIRED, 0);
                globals.mPowerupQrRequired = PowerupQrProgress.isValidRequiredCount(savedPowerupCount)
                        ? savedPowerupCount : 0;
                globals.mRespawnQrEnabled = readBooleanPreference(sharedPreferences, PREF_RESPAWN_QR_ENABLED, true);
                int savedGrenadeDamage = readIntPreference(sharedPreferences, PREF_GRENADE_DAMAGE,
                        Globals.DAMAGE_PER_HIT);
                globals.mGrenadeDamage = Globals.isValidGrenadeDamage(savedGrenadeDamage)
                        ? savedGrenadeDamage : Globals.DAMAGE_PER_HIT;
            }
            mBossWeaponInitialized = false;
            applyBossWeaponRole();
            dismissGameControlDialog();
            mFiringModeButton.setVisibility(View.VISIBLE);
            mStartGameButton.setVisibility(View.VISIBLE);
            mPlayerSettingsButton.setVisibility(View.VISIBLE);
            // Keep local location tracking active in the lobby and solo practice.
            // A dedicated host can still override this with its match GPS setting.
            Globals.getInstance().mUseGPS = true;
            if (sendPlayerLeft && mTcpClient != null) {
                mTcpClient.leaveServer();
            }
            if (!mIsServer) {
                if (mUDPListenerService != null)
                    mUDPListenerService.stopListen();
                if (mTcpClient != null)
                    mTcpClient.stopTcpClient();
            }
            mNetworkStatusIV.setVisibility(View.GONE);
            mNetworkPlayerCountTV.setVisibility(View.GONE);
            mTeamMinusButton.setVisibility(View.VISIBLE);
            mTeamPlusButton.setVisibility(View.VISIBLE);
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            mServerIPTV.setVisibility(View.GONE);
            mGameLimitButton.setVisibility(View.VISIBLE);
            setNetworkMenu(NETWORK_TYPE_ENABLED);
            mPlayerDataButton.setVisibility(View.GONE);
            startGameInviteListening();
        }
        updateGameModeDisplay();
        updateTeamAssignmentScanButton();
        updatePowerupSettingsButton();
        Intent intent = new Intent(NetMsg.NETMSG_GPSSETTING);
        sendBroadcast(intent);
    }

    private void showConnectLayout() {
        RelativeLayout playLayout = findViewById(R.id.play_layout);
        RelativeLayout connectLayout = findViewById(R.id.connect_layout);
        playLayout.setVisibility(View.GONE);
        connectLayout.setVisibility(View.VISIBLE);
        if (mDeviceAddress != null && !mDeviceAddress.isEmpty()) {
            mReconnectButton.setVisibility(View.VISIBLE);
        } else {
            mReconnectButton.setVisibility(View.GONE);
        }
    }

    private void resetBatteryLevel(boolean secondary) {
        (secondary ? mSecondGunBattery : mGunBattery).reset();
        GunPowerMode power = gunPowerMode(secondary);
        power.reset(power.isLowPower());
        mLowPowerWriteAttempts[secondary ? 1 : 0] = 0;
        mBatteryDiagnosticAt[secondary ? 1 : 0] = 0;
        updateBatteryDisplay();
    }

    private void resetVitalStatBars() {
        cancelShieldRegeneration();
        cancelHealthRegeneration();
        cancelRespawnShieldBoost();

        mHealth = Globals.getInstance().mFullHealth;
        mShield = Globals.getInstance().mFullShields;
        mHealthBar.setMax(mHealth);
        mShieldBar.setMax(mShield);
        updateVitalStatBars();
    }

    private void updateVitalStatBars() {
        mHealthBar.setProgress(mHealth);
        mShieldBar.setProgress(mShield + mRespawnShieldBonus + mPowerupShieldBonus);
    }

    private void cancelRespawnShieldBoost() {
        if (mRespawnShieldBoostTimer != null) {
            mRespawnShieldBoostTimer.cancel();
            mRespawnShieldBoostTimer = null;
        }
        mRespawnShieldBonus = 0;
        if (mShieldBar != null) {
            mShieldBar.setMax(Globals.getInstance().mFullShields + mPowerupShieldBonus);
            mShieldBar.setProgressTintList(ColorStateList.valueOf(
                    ContextCompat.getColor(this, android.R.color.holo_blue_dark)));
            updateVitalStatBars();
        }
    }

    private boolean hasRespawnProtection(long receivedAt) {
        return receivedAt < mRespawnProtectionUntil
                && Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING;
    }

    private boolean hasRespawnProtection() {
        return hasRespawnProtection(SystemClock.elapsedRealtime());
    }

    private void startRespawnShieldBoost() {
        startTemporaryShieldBoost((Math.max(0, Globals.getInstance().mFullShields) + 1) / 2);
    }

    private void startTemporaryShieldBoost(int bonus) {
        cancelRespawnShieldBoost();
        mRespawnShieldBonus = Math.max(0, bonus);
        if (mRespawnShieldBonus == 0)
            return;
        mShieldBar.setMax(Globals.getInstance().mFullShields + mRespawnShieldBonus + mPowerupShieldBonus);
        mShieldBar.setProgressTintList(ColorStateList.valueOf(
                ContextCompat.getColor(this, android.R.color.holo_orange_light)));
        updateVitalStatBars();
        mRespawnShieldBoostTimer = new CountDownTimer(RESPAWN_SHIELD_BOOST_MILLISECONDS,
                RESPAWN_SHIELD_BOOST_MILLISECONDS) {
            @Override public void onTick(long millisUntilFinished) {
                // The bonus expires all at once after five seconds.
            }

            @Override public void onFinish() {
                if (mRespawnShieldBoostTimer != this)
                    return;
                cancelRespawnShieldBoost();
                publishPeerRuntimeState();
            }
        };
        mRespawnShieldBoostTimer.start();
    }

    private void cancelShieldRegeneration() {
        if (mShieldTimer != null) {
            mShieldTimer.cancel();
            mShieldTimer = null;
        }
    }

    private void cancelHealthRegeneration() {
        if (mHealthTimer != null) {
            mHealthTimer.cancel();
            mHealthTimer = null;
        }
    }

    private static void hideFeedbackView(View view, int visibility) {
        if (view != null) {
            view.clearAnimation();
            view.setVisibility(visibility);
        }
    }

    private void clearIncomingHitFeedback() {
        if (mIncomingHitCleanup != null) {
            mCombatFeedbackHandler.removeCallbacks(mIncomingHitCleanup);
            mIncomingHitCleanup = null;
        }
        if (mHitAnimation != null) {
            mHitAnimation.stop();
            mHitAnimation = null;
        }
        hideFeedbackView(mIncomingHitFlashView, View.GONE);
        hideFeedbackView(mHitIV, View.GONE);
        // This label is reused for the killer during respawn. Retire both the
        // old fade and its cleanup before the respawn screen takes ownership.
        hideFeedbackView(mEliminatedByTV, View.INVISIBLE);
    }

    private void clearHitConfirmation() {
        if (mHitConfirmationCleanup != null) {
            mCombatFeedbackHandler.removeCallbacks(mHitConfirmationCleanup);
            mHitConfirmationCleanup = null;
        }
        if (mHitPlayerAnimation != null) {
            mHitPlayerAnimation.stop();
            mHitPlayerAnimation = null;
        }
        hideFeedbackView(mHitPlayerIV, View.GONE);
        hideFeedbackView(mHitPlayerNameTV, View.GONE);
        hideFeedbackView(mHitConfirmationTV, View.GONE);
    }

    static int hitSensorMask(byte rawSensorData) {
        return (rawSensorData >>> 4) & 0x0f;
    }

    static int resolveIncomingHitDirection(int sensorMask) {
        boolean left = (sensorMask & HIT_SENSOR_LEFT) != 0;
        boolean right = (sensorMask & HIT_SENSOR_RIGHT) != 0;
        if (left && !right)
            return INCOMING_HIT_DIRECTION_LEFT;
        if (right && !left)
            return INCOMING_HIT_DIRECTION_RIGHT;
        // Front/center, external, both side sensors, and old packets without a
        // sensor mask retain the unmistakable full-screen warning. A single
        // side sensor wins when it is reported together with front/center.
        return INCOMING_HIT_DIRECTION_CENTER;
    }

    private void positionIncomingHitFeedback(int sensorMask) {
        int direction = resolveIncomingHitDirection(sensorMask);
        if (mIncomingHitFlashView != null
                && mIncomingHitFlashView.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            int width = FrameLayout.LayoutParams.MATCH_PARENT;
            int gravity = Gravity.FILL;
            if (direction != INCOMING_HIT_DIRECTION_CENTER) {
                View parent = (View) mIncomingHitFlashView.getParent();
                int parentWidth = parent == null ? 0 : parent.getWidth();
                if (parentWidth <= 0)
                    parentWidth = getResources().getDisplayMetrics().widthPixels;
                width = Math.max(1, parentWidth / 2);
                gravity = direction == INCOMING_HIT_DIRECTION_LEFT
                        ? Gravity.START : Gravity.END;
            }
            FrameLayout.LayoutParams flash = new FrameLayout.LayoutParams(width,
                    FrameLayout.LayoutParams.MATCH_PARENT, gravity);
            mIncomingHitFlashView.setLayoutParams(flash);
        }
        if (mHitIV != null && mHitIV.getLayoutParams() instanceof RelativeLayout.LayoutParams) {
            RelativeLayout.LayoutParams current =
                    (RelativeLayout.LayoutParams) mHitIV.getLayoutParams();
            RelativeLayout.LayoutParams icon = new RelativeLayout.LayoutParams(
                    current.width, current.height);
            boolean centerAndOneSide = (sensorMask & HIT_SENSOR_CENTER) != 0
                    && ((sensorMask & HIT_SENSOR_LEFT) != 0
                    ^ (sensorMask & HIT_SENSOR_RIGHT) != 0);
            mHitIV.setTranslationX(0);
            if (centerAndOneSide) {
                icon.addRule(RelativeLayout.CENTER_IN_PARENT, RelativeLayout.TRUE);
                View parent = (View) mHitIV.getParent();
                int parentWidth = parent == null ? 0 : parent.getWidth();
                if (parentWidth <= 0)
                    parentWidth = getResources().getDisplayMetrics().widthPixels;
                mHitIV.setTranslationX(direction == INCOMING_HIT_DIRECTION_LEFT
                        ? -parentWidth / 4f : parentWidth / 4f);
            } else if (direction == INCOMING_HIT_DIRECTION_LEFT) {
                icon.addRule(RelativeLayout.ALIGN_PARENT_START, RelativeLayout.TRUE);
                icon.addRule(RelativeLayout.CENTER_VERTICAL, RelativeLayout.TRUE);
                icon.setMarginStart((int) (24 * getResources().getDisplayMetrics().density));
            } else if (direction == INCOMING_HIT_DIRECTION_RIGHT) {
                icon.addRule(RelativeLayout.ALIGN_PARENT_END, RelativeLayout.TRUE);
                icon.addRule(RelativeLayout.CENTER_VERTICAL, RelativeLayout.TRUE);
                icon.setMarginEnd((int) (24 * getResources().getDisplayMetrics().density));
            } else {
                icon.addRule(RelativeLayout.CENTER_IN_PARENT, RelativeLayout.TRUE);
            }
            mHitIV.setLayoutParams(icon);
        }
    }

    private void showIncomingHitFeedback(byte hitByPlayerID, int sensorMask) {
        // Coalesce the visual flash, but buzz for every damaging hit.
        vibrateOnHit();
        // A rapid second hit may come from another side. Reposition the active
        // effect immediately without restarting its fade animation.
        positionIncomingHitFeedback(sensorMask);
        // A new hit does not need to restart an effect that is still bright on
        // screen. This keeps rapid-fire damage readable instead of flickering.
        if (mIncomingHitCleanup != null)
            return;
        if (mIncomingHitFlashView != null) {
            mIncomingHitFlashView.setVisibility(View.VISIBLE);
            mIncomingHitFlashView.startAnimation(AnimationUtils.loadAnimation(
                    getApplicationContext(), R.anim.incoming_hit_flash_fadeout));
        }
        if (mHitIV != null) {
            mHitIV.setVisibility(View.VISIBLE);
            mHitIV.setBackgroundResource(R.drawable.hit_animation);
            mHitIV.startAnimation(AnimationUtils.loadAnimation(getApplicationContext(), R.anim.fadeout));
            mHitAnimation = (AnimationDrawable) mHitIV.getBackground();
            mHitAnimation.start();
        }
        playSound(R.raw.hit);
        if (mEliminatedByTV != null) {
            mEliminatedByTV.setVisibility(View.VISIBLE);
            mEliminatedByTV.setText(hitByPlayerID == 0 ? ""
                    : Globals.getInstance().getPlayerName(hitByPlayerID));
            mEliminatedByTV.startAnimation(AnimationUtils.loadAnimation(
                    getApplicationContext(), R.anim.fadeout));
        }
        mIncomingHitCleanup = new Runnable() {
            @Override public void run() {
                if (mIncomingHitCleanup == this)
                    clearIncomingHitFeedback();
            }
        };
        mCombatFeedbackHandler.postDelayed(mIncomingHitCleanup,
                COMBAT_FEEDBACK_DURATION_MILLISECONDS);
    }

    private void showHitConfirmation(Intent intent, boolean alreadyDead, boolean eliminatedNow) {
        // A more recent server response is more useful than a stale one. Clear
        // the prior cleanup so it cannot hide this newer confirmation early.
        clearHitConfirmation();
        if (mHitPlayerIV != null) {
            mHitPlayerIV.setVisibility(View.VISIBLE);
            mHitPlayerIV.setBackgroundResource(alreadyDead || eliminatedNow
                    ? R.drawable.hit_other_player_out_animation
                    : R.drawable.hit_other_player_animation);
            mHitPlayerIV.startAnimation(AnimationUtils.loadAnimation(
                    getApplicationContext(), R.anim.fadeout));
            mHitPlayerAnimation = (AnimationDrawable) mHitPlayerIV.getBackground();
            mHitPlayerAnimation.start();
        }
        if (mHitPlayerNameTV != null) {
            byte hitPlayerID = intent.getByteExtra(UDPListenerService.INTENT_PLAYERID, (byte) 0);
            mHitPlayerNameTV.setText(hitPlayerID == 0 ? ""
                    : Globals.getInstance().getPlayerName(hitPlayerID));
            mHitPlayerNameTV.setVisibility(View.VISIBLE);
            mHitPlayerNameTV.startAnimation(AnimationUtils.loadAnimation(
                    getApplicationContext(), R.anim.fadeout));
        }
        if (mHitConfirmationTV != null) {
            mHitConfirmationTV.setText(alreadyDead ? R.string.combat_feedback_already_dead
                    : R.string.combat_feedback_hit);
            mHitConfirmationTV.setTextSize(TypedValue.COMPLEX_UNIT_SP,
                    alreadyDead ? 52 : 88);
            mHitConfirmationTV.setVisibility(View.VISIBLE);
            mHitConfirmationTV.startAnimation(AnimationUtils.loadAnimation(
                    getApplicationContext(), R.anim.combat_feedback_fadeout));
        }
        mHitConfirmationCleanup = new Runnable() {
            @Override public void run() {
                if (mHitConfirmationCleanup == this)
                    clearHitConfirmation();
            }
        };
        mCombatFeedbackHandler.postDelayed(mHitConfirmationCleanup,
                COMBAT_FEEDBACK_DURATION_MILLISECONDS);
    }

    private void clearCombatFeedback() {
        // Only transient combat UI work uses this handler. Never let an old
        // round's delayed cleanup hide feedback in the next round.
        mCombatFeedbackHandler.removeCallbacksAndMessages(null);
        mScoreFeedbackCleanup = null;
        clearIncomingHitFeedback();
        clearHitConfirmation();
        hideFeedbackView(mShotsFiredIV, View.GONE);
        hideFeedbackView(mScoreIncreaseIV, View.GONE);
        hideFeedbackView(mScoreIncreasePlayerNameTV, View.GONE);
    }

    private void startShieldRegeneration(long delayMilliseconds) {
        cancelShieldRegeneration();
        if (mShield >= Globals.getInstance().mFullShields)
            return;

        mShieldTimer = new CountDownTimer(delayMilliseconds, delayMilliseconds) {
            @Override
            public void onTick(long millisUntilFinished) {
                // Regeneration is applied when the timer completes.
            }

            @Override
            public void onFinish() {
                if (mShieldTimer != this)
                    return;
                mShieldTimer = null;
                if (Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING)
                    return;

                mShield = Math.min(Globals.getInstance().mFullShields, mShield + SHIELD_REGEN_TICK_AMOUNT);
                updateVitalStatBars();
                publishPeerRuntimeState();
                if (mShield < Globals.getInstance().mFullShields)
                    startShieldRegeneration(SHIELD_REGEN_TICK_MILLISECONDS);
            }
        };
        mShieldTimer.start();
    }

    private void startHealthRegeneration(long delayMilliseconds) {
        cancelHealthRegeneration();
        if (mHealth <= 0 || mHealth >= Globals.getInstance().mFullHealth)
            return;

        mHealthTimer = new CountDownTimer(delayMilliseconds, delayMilliseconds) {
            @Override
            public void onTick(long millisUntilFinished) {
                // Regeneration is applied when the timer completes.
            }

            @Override
            public void onFinish() {
                if (mHealthTimer != this)
                    return;
                mHealthTimer = null;
                if (Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING || mHealth <= 0)
                    return;

                mHealth = Math.min(Globals.getInstance().mFullHealth,
                        mHealth + HEALTH_REGEN_TICK_AMOUNT);
                updateVitalStatBars();
                publishPeerRuntimeState();
                if (mHealth < Globals.getInstance().mFullHealth)
                    startHealthRegeneration(HEALTH_REGEN_TICK_MILLISECONDS);
            }
        };
        mHealthTimer.start();
    }

    private boolean survivesDamage(int damage) {
        if (isOriginalZombieProtected())
            return true;
        return hasRespawnProtection() || hasPowerup(Powerups.INVULNERABLE)
                || mHealth + mShield + mRespawnShieldBonus + mPowerupShieldBonus + damage > 0;
    }

    private boolean isOriginalZombie() {
        Globals globals = Globals.getInstance();
        return globals.mInfectionMode && globals.mPlayerID == 1;
    }

    private boolean isOriginalZombieProtected() {
        return isOriginalZombie() && mScore < ORIGINAL_ZOMBIE_PROTECTED_KILLS;
    }

    private boolean hasOriginalZombieFastReload() {
        return isOriginalZombie() && currentDeathCount() == 0;
    }

    private void takeDamage(int damage) {
        if (damage < 0 && (hasRespawnProtection() || hasPowerup(Powerups.INVULNERABLE))) return;
        int remainingDamage = Math.max(0, -damage);
        int powerupDamage = Math.min(mPowerupShieldBonus, remainingDamage);
        mPowerupShieldBonus -= powerupDamage;
        remainingDamage -= powerupDamage;
        int bonusDamage = Math.min(mRespawnShieldBonus, remainingDamage);
        mRespawnShieldBonus -= bonusDamage;
        remainingDamage -= bonusDamage;
        int shieldDamage = Math.min(mShield, remainingDamage);
        mShield -= shieldDamage;
        remainingDamage -= shieldDamage;
        mHealth = Math.max(0, mHealth + Math.max(0, damage) - remainingDamage);
        updateVitalStatBars();
        publishPeerRuntimeState();
        if (!Globals.getInstance().mBossMode) {
            startShieldRegeneration(SHIELD_REGEN_DELAY_MILLISECONDS);
            startHealthRegeneration(HEALTH_REGEN_DELAY_MILLISECONDS);
        } else {
            cancelShieldRegeneration();
            cancelHealthRegeneration();
        }
    }

    /**
     * Hit packet sequence numbers belong to a physical blaster session, not a
     * game round. The small shot IDs repeat, so state retained from a completed
     * round must not suppress a real hit in the next one.
     */
    private void resetRoundTelemetryState() {
        mRespawnProtectionUntil = 0;
        // Freeze out the previous round even during the new countdown.
        BluetoothLeService.beginTelemetryLife();
        Arrays.fill(mLastGunTelemetryLife, BluetoothLeService.telemetryLife());
        for (GunHitHistory history : mGunHitHistory) history.reset();
        mDualGunHitDeduper.reset();
        mLastHitMessage = 0;
        Arrays.fill(mLastAlreadyDeadFeedbackAt, 0);
        mLastShotFired = 0;
        mEmptyTriggerCount = 0;
        mHitsTaken = 0;
        if (mHitsTakenTV != null)
            mHitsTakenTV.setText("0");
    }

    private void startGame() { startGame(null); }

    private void startGame(Intent start) {
        if (AdbUpdateReceiver.held()) return;
        if (mMatchSession.active() && (!mUseNetwork || start == null
                || !start.hasExtra(NetMsg.INTENT_START_AT)
                || !allowsMatchHost(Globals.getInstance().mServerIP))) return;
        com.simplecoil.protocol.RoundRoster roster = Globals.getInstance().mRoundRoster;
        com.simplecoil.protocol.RoundRoster.Member returning = roster == null ? null
                : roster.person(LiveJoin.identity(this));
        boolean qrJoin = start != null && start.getBooleanExtra(LiveJoin.INTENT, false)
                && roster != null && roster.token.equals(start.getStringExtra(NetMsg.INTENT_ROUND_TOKEN))
                && returning != null && returning.active && returning.id == Globals.getInstance().mPlayerID;
        if (start != null && mUDPListenerService != null && mUDPListenerService.isRoundComplete(
                start.getStringExtra(NetMsg.INTENT_ROUND_TOKEN))) return;
        if (mUseNetwork && Globals.getInstance().mLocalLobbyBenched && !mIsServer && !qrJoin)
            return;
        long waitRemaining = Math.max(0, mNextGameStartAllowedAt - SystemClock.elapsedRealtime());
        long scheduledStart = start == null ? 0 : start.getLongExtra(NetMsg.INTENT_START_AT, 0);
        // The current host decides when a new network round may start. A
        // delayed end receipt near the 60-second boundary must not make one
        // client reject a legitimate quick restart accepted by everybody else.
        boolean hostScheduledStart = mUseNetwork && start != null && start.hasExtra(NetMsg.INTENT_START_AT)
                && TcpServer.isValidRoundToken(start.getStringExtra(NetMsg.INTENT_ROUND_TOKEN));
        if (!qrJoin && !hostScheduledStart && waitRemaining > 0 && scheduledStart < mNextGameStartAllowedAt) {
            Log.w(TAG, "Ignoring a game start during the 30-second cooldown");
            return;
        }
        if (mUseNetwork && !networkServicesReady()) {
            Log.w(TAG, "Ignoring game start before network services are ready");
            return;
        }
        if (Globals.getInstance().mTournamentMode)
            Globals.getInstance().applyTournamentRules();
        if (Globals.getInstance().mInfectionMode) {
            if (!qrJoin) Globals.getInstance().resetInfectedPlayers();
            if (roster != null) for (com.simplecoil.protocol.RoundRoster.Member member : roster.members())
                if (roster.seat(member.id) == member && member.infected)
                    Globals.getInstance().setPlayerInfected((byte) member.id, true);
            Globals.getInstance().applyInfectionGameLimits();
        }
        applyBossWeaponRole();
        if (Globals.getInstance().mTournamentMode)
            setRecoil(true);
        final boolean peerGame = mUseNetwork && !isDedicatedServerConnection();
        final String peerRoundToken = start == null ? null
                : start.getStringExtra(NetMsg.INTENT_ROUND_TOKEN);
        if (peerGame && !TcpServer.isValidRoundToken(peerRoundToken)) {
            // TCP start announcements carry the nonce used to authenticate peer
            // UDP ENDGAME packets. Never begin a peer round that could accept an
            // old, unscoped datagram.
            Log.w(TAG, "Ignoring peer game start without a valid round token");
            return;
        }
        mHasSynchronizedStart = start != null && start.hasExtra(NetMsg.INTENT_START_AT);
        mSynchronizedStartAt = mHasSynchronizedStart ? start.getLongExtra(NetMsg.INTENT_START_AT, 0) : 0;
        mSynchronizedEndAt = mHasSynchronizedStart ? start.getLongExtra(NetMsg.INTENT_END_AT, 0) : 0;
        mSynchronizedRoundID = mHasSynchronizedStart
                ? start.getLongExtra(NetMsg.INTENT_ROUND_ID, 0) : 0;
        mLocalRoundStartedAt = -1;
        mLocalGameStartAt = 0;
        mPeerOrderedEndPending = mPeerOrderedEndDelivered = false;
        mPeerOrderedEndTeam = 0;
        mPeerOrderedEndOutcome = null;
        resetClientRoundReportWait();
        String analyticsToken = TcpServer.isValidRoundToken(peerRoundToken)
                ? peerRoundToken : UUID.randomUUID().toString();
        if (!analyticsToken.equals(mRoundAnalyticsToken)) {
            mRoundAnalyticsToken = analyticsToken;
            mRoundShots = mRoundConfirmations = 0;
            mRoundStreaks.reset();
            mRoundSkillBefore = PlayerHistory.beginRound(this, analyticsToken);
        }
        resetPowerups(true);
        if (mHasSynchronizedStart && mSynchronizedEndAt > 0
                && mSynchronizedEndAt <= SystemClock.elapsedRealtime()) {
            endGame();
            return;
        }
        // The boss may freely change modes once play begins, but every new
        // round starts from the advertised automatic-fire advantage.
        if (isLocalBoss()) {
            mCurrentShotMode = Globals.SHOT_MODE_FULL_AUTO;
            mBossWeaponInitialized = true;
        }
        // A no-QR balanced assignment may arrive immediately before STARTGAME.
        // Refresh the local team before any score or friendly-fire path uses it.
        mRoundGunBatteries.begin(TcpServer.isValidRoundToken(peerRoundToken) ? peerRoundToken
                : java.util.UUID.randomUUID().toString(), LiveJoin.identity(this), System.currentTimeMillis());
        saveRoundGunBatteries();
        displayCurrentTeam();
        resetRoundTelemetryState();
        mGameControlGeneration++;
        mEndVotePrompted = false;
        if (peerGame || !mUseNetwork) {
            Globals.getInstance().mEndGameVotes = 0;
            Globals.getInstance().mEndGameVoteRequested = false;
        }
        mKillStreakVoice.resetStreak();
        clearCombatFeedback();
        setGameVolumeToMaximum();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        enableGameLock();
        mScore = 0;
        mScoreTV.setText("0");
        mTeamScore = 0;
        mTeamScoreTV.setText("0");
        mCarriedFlagTeam = 0;
        mCtfCaptures = 0;
        Arrays.fill(mKnownFlagCarriers, 0);
        Arrays.fill(mKnownCtfScores, 0);
        stopFlagSiren();
        if (mHasLivesLimit)
            mEliminationCount = mLives;
        else
            mEliminationCount = 0;
        mEliminationCountTV.setText(getString(R.string.integer,mEliminationCount));
        if (qrJoin) {
            clearRoundSitOut();
            mScore = returning.kills;
            mEliminationCount = mHasLivesLimit ? Math.max(0, mLives - returning.deaths) : returning.deaths;
            mCtfCaptures = returning.captures;
            mScoreTV.setText(String.valueOf(mScore));
            mEliminationCountTV.setText(String.valueOf(mEliminationCount));
        }
        resetVitalStatBars();
        mPowerupQrProgress.reset();
        mEliminatedTV.setText(R.string.starting_game_label);
        mStartGameButton.setVisibility(View.GONE);
        updatePowerupScanButton();
        mTeamMinusButton.setVisibility(View.INVISIBLE);
        mTeamPlusButton.setVisibility(View.INVISIBLE);
        mGameLimitButton.setVisibility(View.GONE);
        mPlayerSettingsButton.setVisibility(View.GONE);
        if (mUseNetwork) {
            Globals.getInstance().removeBenchedPlayersFromGameRoster();
            displayInGameNetworkingOptions();
            dismissGameControlDialog();
            updateInGameEndControl();
            // Install the UI-side token immediately before changing the
            // listener's round. This keeps the two checks adjacent while
            // still allowing the first accepted current-round event through.
            // Protocol 21 uses the round token for both peer and dedicated
            // UDP state ticks. Keep it so tokened recovery updates from a
            // dedicated host are not mistaken for stale peer-round events.
            mActivePeerRoundToken = TcpServer.isValidRoundToken(peerRoundToken)
                    ? peerRoundToken : null;
            rememberMatch(Globals.getInstance().mServerIP, mActivePeerRoundToken);
            mUDPListenerService.startGame(peerGame, peerRoundToken, peerGame && mIsServer);
        } else {
            mActivePeerRoundToken = null;
            displayAllNetworkingOptions(false);
            mEndGameButton.setVisibility(View.VISIBLE);
        }
        mUseNetworkingButton.setVisibility(View.INVISIBLE);
        mFiringModeButton.setVisibility(View.INVISIBLE);
        setPlayingShotsCounter(true);
        mStartGameTimer = true;
        setShotMode(mCurrentShotMode); // make sure that the shot mode is correctly set at the start of each game
        startSpawn("");
        updateGrenadePairingDisplay();
        updateGpsCoordinatesDisplay();
        if (mHasSynchronizedStart && mSynchronizedEndAt > 0 && !mGameTimerRunning
                && Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
            startGameCountdownMillis(Math.max(0, mSynchronizedEndAt - SystemClock.elapsedRealtime()));
    }

    /**
     * TcpClient may improve its conversion of the host monotonic clock while
     * this phone is still waiting for a synchronized start.  Accept only the
     * same round, keep the countdown tied to the adjusted deadline, and never
     * let a late packet restart a live game.
     */
    private void applySynchronizedStartAdjustment(Intent adjustment) {
        if (!mStartGameTimer || !mHasSynchronizedStart
                || Globals.getInstance().mGameState != Globals.GAME_STATE_ELIMINATED)
            return;
        long roundID = adjustment.getLongExtra(NetMsg.INTENT_ROUND_ID, 0);
        long adjustedStartAt = adjustment.getLongExtra(NetMsg.INTENT_START_AT, -1);
        long adjustedEndAt = adjustment.getLongExtra(NetMsg.INTENT_END_AT, 0);
        if (mSynchronizedRoundID <= 0 || roundID != mSynchronizedRoundID || adjustedStartAt < 0
                || (adjustedEndAt > 0 && adjustedEndAt < adjustedStartAt))
            return;
        long previousStartAt = mSynchronizedStartAt;
        mSynchronizedStartAt = adjustedStartAt;
        mSynchronizedEndAt = adjustedEndAt;
        long remaining = synchronizedStartRemaining();
        if (adjustedStartAt != previousStartAt && mGameStartClosingAudio != null
                && mGameStartClosingAudio.isPlaying()) {
            if (remaining >= mGameStartClosingDurationMs) {
                // A later clock correction moved the whole clip back into the
                // future. Cancel this play and re-arm it against the new target.
                mGameStartClosingAudio.stop();
                mLastSpokenGameStartSecond = 1;
                scheduleGameStartClosingVoice(remaining);
            } else {
                mGameStartClosingAudio.alignToRemaining(remaining);
            }
        }
        updateSpawnCountdown(remaining, true, false);
        announceGameStartCountdown(remaining);
        if (mSynchronizedEndAt > 0 && mGameTimerRunning)
            startGameCountdownMillis(Math.max(0, mSynchronizedEndAt - SystemClock.elapsedRealtime()));
        if (remaining == 0 && mSpawnTimer != null) {
            CountDownTimer timer = mSpawnTimer;
            mSpawnTimer = null;
            timer.cancel();
            announceGameStartCountdown(0);
            finishSpawn(false);
        }
    }

    private void confirmEndGame() {
        if (Globals.getInstance().mGameState == Globals.GAME_STATE_NONE
                || roundEndReportPending()
                || (mGameExitDialog != null && mGameExitDialog.isShowing())) return;
        final long generation = mGameControlGeneration;
        final String roundToken = mActivePeerRoundToken;
        final boolean network = mUseNetwork;
        final boolean cancelCountdown = canHostCancelCountdown(roundToken);
        final boolean voted = (Globals.getInstance().mEndGameVotes
                & EndGameVotes.playerBit(Globals.getInstance().mPlayerID)) != 0;
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(R.string.end_game_dialog_title);
        if (cancelCountdown) {
            builder.setTitle(R.string.cancel_game_countdown)
                    .setMessage(R.string.cancel_game_countdown_message)
                    .setPositiveButton(R.string.cancel_game_countdown, (dialog, which) -> {
                        if (generation == mGameControlGeneration
                                && !requestPeerOrderedRoundEnd(roundToken))
                            Toast.makeText(this, R.string.cancel_game_countdown_expired,
                                    Toast.LENGTH_SHORT).show();
                    })
                    .setNeutralButton(R.string.quit_game_button, (dialog, which) -> {
                        if (generation == mGameControlGeneration) confirmQuitGame();
                    });
        } else if (network) {
            builder.setMessage(getString(R.string.end_game_vote_message,
                    Long.bitCount(Globals.getInstance().mEndGameVotes)))
                    .setPositiveButton(voted ? R.string.end_game_vote_withdraw : R.string.end_game_vote_agree,
                            (dialog, which) -> {
                                if (generation == mGameControlGeneration)
                                    submitEndGameVote(roundToken, !voted);
                            })
                    .setNeutralButton(R.string.quit_game_button, (dialog, which) -> {
                        if (generation == mGameControlGeneration) confirmQuitGame();
                    });
        } else {
            builder.setMessage(R.string.end_game_dialog_message)
                    .setPositiveButton(R.string.yes, (dialog, which) -> {
                        if (generation == mGameControlGeneration) endGame();
                    });
        }
        builder.setNegativeButton(cancelCountdown ? R.string.no : R.string.cancel, null);
        showGameControlDialog(builder);
    }

    private void submitEndGameVote(String roundToken, boolean approve) {
        if (!mUseNetwork || Globals.getInstance().mGameState == Globals.GAME_STATE_NONE
                || roundToken == null || !roundToken.equals(mActivePeerRoundToken)) return;
        boolean sent = isDedicatedServerConnection()
                ? mTcpClient.voteToEndGame(roundToken, approve)
                : mUDPListenerService != null && mUDPListenerService.voteToEndGame(roundToken, approve);
        if (!sent)
            Toast.makeText(this, R.string.end_game_vote_failed, Toast.LENGTH_SHORT).show();
    }

    private void showGameControlDialog(AlertDialog.Builder builder) {
        dismissGameControlDialog();
        AlertDialog dialog = builder.create();
        mGameExitDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (mGameExitDialog == dialog) mGameExitDialog = null;
        });
        dialog.show();
    }

    private void dismissGameControlDialog() {
        AlertDialog dialog = mGameExitDialog;
        mGameExitDialog = null;
        if (dialog != null) dialog.dismiss();
    }

    /** Leave remains available during countdown, play, and respawn. */
    private void confirmQuitGame() {
        if (eventControlsRestricted()) {mEventKiosk.showOrganizerUnlock();return;}
        if (Globals.getInstance().mGameState == Globals.GAME_STATE_NONE) return;
        final long generation = mGameControlGeneration;
        showGameControlDialog(new AlertDialog.Builder(this)
                .setTitle(R.string.quit_game_dialog_title)
                .setMessage(R.string.quit_game_dialog_message)
                .setPositiveButton(R.string.quit_game_button, (dialog, which) -> {
                    if (generation == mGameControlGeneration
                            && Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) quitGame();
                })
                .setNegativeButton(R.string.cancel, null));
    }

    private void quitGame() {
        if (mUseNetwork && isDedicatedServerConnection()) {
            mTcpClient.quitGame();
        } else if (mUseNetwork && mUDPListenerService != null) {
            mUDPListenerService.announcePeerQuit();
            if (!mIsServer && mTcpClient != null) mTcpClient.quitGame();
        }
        if (mUseNetwork && Globals.getInstance().mRoundRoster != null)
            Globals.getInstance().mRoundRoster.leave(Globals.getInstance().mPlayerID);
        // Do not auto-accept another invitation into the round just left.
        Globals.getInstance().mLocalLobbyBenched = mUseNetwork;
        Globals.getInstance().mWaitingForLobbyRoundEnd = mUseNetwork;
        Globals.getInstance().mSittingOutRoundToken = mActivePeerRoundToken;
        mJoinedFromGameInvite = false;
        endGame(true);
    }

    private boolean isTournamentClient() {
        return mUseNetwork && !mIsServer && Globals.getInstance().mTournamentMode;
    }

    private void updateInGameEndControl() {
        if (mEndNetworkGameButton == null) return;
        Globals globals = Globals.getInstance();
        mEndNetworkGameButton.setText(canHostCancelCountdown(mActivePeerRoundToken)
                ? getString(R.string.cancel_game_countdown) : globals.mEndGameVoteRequested
                ? getString(R.string.end_game_vote_progress, Long.bitCount(globals.mEndGameVotes))
                : getString(R.string.game_controls_button));
        mEndNetworkGameButton.setEnabled(!roundEndReportPending());
        mEndNetworkGameButton.setVisibility(View.VISIBLE);
    }

    private void showEndGameVoteRequest() {
        if (!mUseNetwork || Globals.getInstance().mGameState == Globals.GAME_STATE_NONE) return;
        updateInGameEndControl();
        long votes = Globals.getInstance().mEndGameVotes;
        if (mActivityResumed && Globals.getInstance().mEndGameVoteRequested
                && !mEndVotePrompted && !EndGameVotes.hasQuorum(votes)
                && (votes & EndGameVotes.playerBit(Globals.getInstance().mPlayerID)) == 0) {
            mEndVotePrompted = true;
            confirmEndGame();
        }
    }

    private void enableGameLock() {
        if (isFinishing() || isDestroyed())
            return;
        // Some Android 5.1 devices briefly ignore sticky visibility flags when
        // focus changes. The window flag keeps the top status bar removed too.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().getDecorView().setSystemUiVisibility(GAME_LOCK_SYSTEM_UI_FLAGS);
    }

    private void disableGameLock() {
        if (!isFinishing() && !isDestroyed()) {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        }
    }

    private void updateGpsCoordinatesDisplay() {
        if (mGpsCoordinatesTV == null)
            return;
        Globals globals = Globals.getInstance();
        if (!globals.mUseGPS) mLastGpsFixElapsedMs = -1;
        String text = !globals.mUseGPS ? getString(R.string.gps_mode_disabled)
                : Globals.isValidCoordinates(mLastGpsLongitude, mLastGpsLatitude)
                && Globals.isFreshGpsFix(mLastGpsFixElapsedMs, SystemClock.elapsedRealtime())
                ? getString(R.string.gps_coordinates_format, mLastGpsLatitude, mLastGpsLongitude)
                : getString(R.string.gps_acquiring);
        mGpsCoordinatesTV.setVisibility(globals.mGameState == Globals.GAME_STATE_NONE
                ? View.GONE : View.VISIBLE);
        if (!android.text.TextUtils.equals(mGpsCoordinatesTV.getText(), text))
            mGpsCoordinatesTV.setText(text);
        TextView lobbyGps = findViewById(R.id.lobby_gps_coordinates);
        if (lobbyGps != null && !android.text.TextUtils.equals(lobbyGps.getText(), text))
            lobbyGps.setText(text);
    }

    private void updateGrenadePairingDisplay() {
        int status = mPendingGrenadeID != 0 ? R.string.grenade_status_confirm
                : mGrenadePairingInProgress ? R.string.grenade_status_pairing
                : Globals.getInstance().mPairedGrenadeID == 0
                ? R.string.grenade_status_unpaired : R.string.grenade_status_paired;
        String statusText = mPendingGrenadeID != 0
                ? getString(status, mPendingGrenadeID & 0xff) : getString(status);
        lobbyText(R.id.lobby_grenade_status, statusText);
        findViewById(R.id.lobby_grenade_status).setVisibility(View.GONE);
        findViewById(R.id.lobby_grenade_confirm_button).setVisibility(View.GONE);
        TextView gameStatus = findViewById(R.id.grenade_status_tv);
        if (gameStatus != null) {
            gameStatus.setVisibility(View.GONE);
            lobbyText(R.id.grenade_status_tv, statusText);
        }
        findViewById(R.id.grenade_confirm_button).setVisibility(View.GONE);
    }

    private void confirmGrenadePairing() {
        if (mPendingGrenadeID == 0)
            return;
        byte grenadeID = mPendingGrenadeID;
        clearPendingGrenadePairing();
        Globals globals = Globals.getInstance();
        globals.mPairedGrenadeID = grenadeID;
        updateGrenadePairingDisplay();
        publishGrenadePairing();
        Toast.makeText(getApplicationContext(), R.string.grenade_paired_toast,
                Toast.LENGTH_SHORT).show();
    }

    private void clearPendingGrenadePairing() {
        if (mGrenadeConfirmTimeout != null) {
            mWeaponPairingHandler.removeCallbacks(mGrenadeConfirmTimeout);
            mGrenadeConfirmTimeout = null;
        }
        mPendingGrenadeID = 0;
    }

    private void publishGrenadePairing() {
        if (!mUseNetwork)
            return;
        if (isDedicatedServerConnection())
            mTcpClient.sendPlayerGrenade();
        if (mUDPListenerService != null)
            mUDPListenerService.publishPeerGrenadePairing();
    }

    private boolean isLocationReadyForTracking() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            LocationManager manager = (LocationManager) getSystemService(LOCATION_SERVICE);
            return manager != null && manager.isLocationEnabled();
        }
        return Settings.Secure.getInt(getContentResolver(), Settings.Secure.LOCATION_MODE,
                Settings.Secure.LOCATION_MODE_OFF) == Settings.Secure.LOCATION_MODE_HIGH_ACCURACY;
    }

    private void checkLocationSettingsOnLaunch() {
        if (!mActivityResumed || isFinishing() || isDestroyed()
                || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
            return;
        if (isLocationReadyForTracking()) {
            mLocationSettingsPromptShown = false;
            return;
        }
        if (mLocationSettingsPromptShown) return;
        mLocationSettingsPromptShown = true;
        mLocationSettingsDialog = new AlertDialog.Builder(this)
                .setTitle(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                        ? R.string.location_settings_prompt_title
                        : R.string.location_settings_prompt_high_accuracy_title)
                .setMessage(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                        ? R.string.location_settings_prompt_modern
                        : R.string.location_settings_prompt_high_accuracy)
                .setPositiveButton(R.string.location_settings_open, (dialog, which) -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
                    } catch (ActivityNotFoundException e) {
                        Log.w(TAG, "Unable to open Android location settings", e);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        mLocationSettingsDialog.setOnDismissListener(dialog -> mLocationSettingsDialog = null);
        mLocationSettingsDialog.show();
    }

    private void receiveLocalGpsLocation(Intent intent) {
        double latitude = intent.getDoubleExtra(NetMsg.INTENT_LATITUDE, Double.NaN);
        double longitude = intent.getDoubleExtra(NetMsg.INTENT_LONGITUDE, Double.NaN);
        long now = SystemClock.elapsedRealtime();
        boolean hasMeasurementTime = intent.hasExtra(NetMsg.INTENT_GPS_FIX_ELAPSED_MS);
        long fixElapsedMs = intent.getLongExtra(NetMsg.INTENT_GPS_FIX_ELAPSED_MS, now);
        boolean olderMeasuredFix = hasMeasurementTime && mLastGpsHasMeasurementTime
                && fixElapsedMs < mLastGpsFixElapsedMs;
        if (Globals.isValidCoordinates(longitude, latitude)
                && Globals.isFreshGpsFix(fixElapsedMs, now)
                // Reject reordered measured fixes before they can downgrade a
                // newer good fix and restart its inactivity grace period.
                && !olderMeasuredFix) {
            mLastGpsLatitude = latitude;
            mLastGpsLongitude = longitude;
            mLastGpsFixElapsedMs = fixElapsedMs;
            // Missing quality must restore legacy behavior, not inherit the
            // previous fix's quality or fabricate a fresh measurement time.
            mLastGpsHasAccuracy = intent.getBooleanExtra(NetMsg.INTENT_GPS_HAS_ACCURACY, false);
            mLastGpsAccuracyMeters = intent.getFloatExtra(NetMsg.INTENT_GPS_ACCURACY_METERS, Float.NaN);
            mLastGpsProvider = intent.getStringExtra(NetMsg.INTENT_GPS_PROVIDER);
            mLastGpsHasMeasurementTime = hasMeasurementTime;
            recordGpsPlayerActivity(longitude, latitude);
        } else if (!olderMeasuredFix) {
            // Keep invalid positions off the HUD, but do not infer standing
            // still from the previous fix after a new unusable observation.
            mStationaryGpsTracker.reset();
        }
        updateGpsCoordinatesDisplay();
    }

    private boolean showGameStartWaitIfNeeded() {
        long remaining = Math.max(0, mNextGameStartAllowedAt - SystemClock.elapsedRealtime());
        if (remaining == 0)
            return false;
        Toast.makeText(getApplicationContext(), getString(R.string.next_game_wait,
                (remaining + 999) / 1000), Toast.LENGTH_SHORT).show();
        return true;
    }

    private GameOutcome.Result completedRoundOutcome() {
        if (mHasLivesLimit && mEliminationCount <= 0)
            return GameOutcome.Result.LOST;
        Globals globals = Globals.getInstance();
        if (globals.mInfectionMode)
            return !globals.isPlayerInfected(globals.mPlayerID) && mHealth > 0
                    ? GameOutcome.Result.WON : GameOutcome.Result.LOST;
        if (globals.mCaptureTheFlag) {
            int localTeam = globals.calcNetworkTeam(globals.mPlayerID);
            int otherTeam = localTeam == 1 ? 2 : 1;
            if (localTeam >= 1 && localTeam <= 2) {
                if (mKnownCtfScores[localTeam] > mKnownCtfScores[otherTeam])
                    return GameOutcome.Result.WON;
                if (mKnownCtfScores[localTeam] < mKnownCtfScores[otherTeam])
                    return GameOutcome.Result.LOST;
                return GameOutcome.Result.TIED;
            }
        }
        if (mUseNetwork && mUDPListenerService != null) {
            GameOutcome.Result result = GameOutcome.result(globals, globals.mPlayerID, mScore, mTeamScore,
                    mUDPListenerService.getRoundScoresSnapshot());
            if (result != GameOutcome.Result.UNKNOWN)
                return result;
        }
        if ((globals.mGameLimit & Globals.GAME_LIMIT_SCORE) != 0 && globals.mScoreLimit > 0)
            return (globals.mGameMode == Globals.GAME_MODE_FFA ? mScore : mTeamScore)
                    >= globals.mScoreLimit ? GameOutcome.Result.WON : GameOutcome.Result.LOST;
        // An offline game has no opposing scoreboard. Survival is its result.
        return mHealth > 0 ? GameOutcome.Result.WON : GameOutcome.Result.LOST;
    }

    private void clearRoundSitOut() {
        Globals globals = Globals.getInstance();
        globals.mLocalLobbyBenched = false;
        globals.mWaitingForLobbyRoundEnd = false;
        globals.mSittingOutRoundToken = null;
        globals.mLobbyRoundActive = false;
    }

    private void endGame() { endGame(false); }

    private boolean canRetainLobbyAfterRound() {
        if (!mUseNetwork || !mReady)
            return false;
        return mIsServer ? mTcpServer != null && mTcpServer.isTcpServerReady()
                : mTcpClient != null && mTcpClient.hasClientSession(Globals.getInstance().mServerIP);
    }

    /** Read the immutable matching report before any service clears its round. */
    private RoundReport completedRoundReport() {
        String token = mActivePeerRoundToken;
        if (!mUseNetwork || !TcpServer.isValidRoundToken(token)) return null;
        RoundReport report = mIsServer && mTcpServer != null
                ? mTcpServer.freezeCompletedRoundReport(token)
                : mTcpClient == null ? null : mTcpClient.getCompletedRoundReport(token);
        return report != null && token.equals(report.roundToken)
                && report.playerID == (Globals.getInstance().mPlayerID & 255) ? report : null;
    }

    private void endGame(boolean leaveOnly) {
        if (!leaveOnly && awaitClientRoundReport()) return;
        if (!leaveOnly && mIsServer && mTcpServer != null
                && Globals.getInstance().mGameState != Globals.GAME_STATE_NONE
                && !mStartGameTimer && !mPeerOrderedEndDelivered) {
            if (requestPeerOrderedRoundEnd()) return;
        }
        final boolean retainLobby = !leaveOnly && canRetainLobbyAfterRound();
        // A local timer, score result or exit cannot authorize a participant
        // to start a side game. Only the host/validated shared end unlocks it.
        if (!leaveOnly && (!mUseNetwork || mIsServer)) releaseMatch();
        if (leaveOnly && mUseNetwork && mIsServer && mMatchSession.active()) {
            // The existing peer protocol hands a deliberately departing host's
            // SAME round to the lowest remaining player ID. Follow that host
            // while sitting out, rather than waiting on our retired endpoint.
            int nextID = Globals.MAX_PLAYER_ID + 1;
            InetAddress nextHost = null;
            Globals.getmTeamIPMapSemaphore();
            try {
                for (Map.Entry<Byte, InetAddress> entry : Globals.getInstance().mTeamIPMap.entrySet()) {
                    int id = entry.getKey() & 255;
                    if (id > 0 && id < nextID && id != Globals.getInstance().mPlayerID
                            && entry.getValue() != null && LiveJoin.active(id)) {
                        nextID = id;
                        nextHost = entry.getValue();
                    }
                }
            } finally { Globals.getInstance().mTeamIPMapSemaphore.release(); }
            if (nextHost != null) mMatchSession.handoff(nextHost.getHostAddress(), mMatchSession.token());
        }
        boolean wasPlaying = Globals.getInstance().mGameState != Globals.GAME_STATE_NONE;
        if (wasPlaying && !leaveOnly && mUseNetwork) {
            mSharedLobby.awaitReturn(Globals.getInstance().mServerIP, SystemClock.elapsedRealtime());
            if (mIsServer && mUDPListenerService != null)
                mResumePeerHostSince = Math.max(0, mUDPListenerService.hostStartedAt());
        } else if (leaveOnly) {
            mSharedLobby.clear();
            mResumePeerHostSince = -1;
        }
        if (!leaveOnly) clearRoundSitOut();
        mLobbyNotice = null;
        mGameControlGeneration++;
        dismissGameControlDialog();
        mEndVotePrompted = false;
        Globals.getInstance().mEndGameVotes = 0;
        Globals.getInstance().mEndGameVoteRequested = false;
        boolean completedRound = Globals.getInstance().mGameState != Globals.GAME_STATE_NONE
                && !mStartGameTimer;
        GameOutcome.Result roundOutcome = completedRound ? mClientRoundEndOutcome != null
                ? mClientRoundEndOutcome : mPeerOrderedEndOutcome != null
                ? mPeerOrderedEndOutcome : completedRoundOutcome()
                : GameOutcome.Result.UNKNOWN;
        if (completedRound)
            mNextGameStartAllowedAt = Math.max(mNextGameStartAllowedAt,
                    com.simplecoil.protocol.RoundRestart.allowedAt(SystemClock.elapsedRealtime(),
                            leaveOnly ? -1 : mHasSynchronizedStart ? mSynchronizedStartAt : mLocalRoundStartedAt));
        if (completedRound) {
            Globals globals = Globals.getInstance();
            boolean teamGame = mUseNetwork && globals.mGameMode != Globals.GAME_MODE_FFA;
            RoundReport report = leaveOnly ? null : completedRoundReport();
            boolean completeReport = report != null && report.complete;
            int kills = report == null ? mScore : completeReport ? report.kills : Math.max(mScore, report.kills);
            int deaths = report == null ? currentDeathCount() : completeReport ? report.deaths
                    : Math.max(currentDeathCount(), report.deaths);
            boolean analytics = TcpServer.isValidRoundToken(mRoundAnalyticsToken);
            int before = report != null ? report.skillBefore : mRoundSkillBefore;
            if (analytics || mUseNetwork)
                PlayerHistory.recordRound(this, analytics ? mRoundAnalyticsToken : mActivePeerRoundToken,
                        kills, deaths);
            int after = completeReport ? report.skillAfter : PlayerHistory.skillIndex(this);
            mLastGameStats = new LastGameStats(lobbyGameModeLabel(),
                    teamGame ? getString(R.string.lobby_team_format, mClientRoundEndPending
                            ? mClientRoundEndTeam : mPeerOrderedEndPending
                            ? mPeerOrderedEndTeam : globals.calcNetworkTeam(globals.mPlayerID))
                            : "", kills, deaths, mHitsTaken, teamGame ? mTeamScore : -1,
                    leaveOnly, globals.mCaptureTheFlag, analytics || report != null,
                    completeReport,
                    report == null ? mRoundShots : completeReport ? report.shots : Math.max(mRoundShots, report.shots),
                    report == null ? mRoundConfirmations : report.hits,
                    report == null ? mRoundStreaks.bestKillStreak() : completeReport ? report.bestKillStreak
                            : Math.max(mRoundStreaks.bestKillStreak(), report.bestKillStreak),
                    report == null ? mRoundStreaks.bestDeathStreak() : completeReport ? report.bestDeathStreak
                            : Math.max(mRoundStreaks.bestDeathStreak(), report.bestDeathStreak),
                    before, after);
            mLastGameStats.save(getSharedPreferences(PREF_NAME, MODE_PRIVATE));
            mLastGameStatsLoaded = true;
        }
        mRoundGunBatteries.finish();
        saveRoundGunBatteries();
        mLastHostBatteryAt = -5_000;
        publishHostBatteryStatus();
        mRespawnProtectionUntil = 0;
        Globals.getInstance().mGameState = Globals.GAME_STATE_NONE;
        updateGrenadePairingDisplay();
        updateSecondGunControls();
        mPowerupQrProgress.reset();
        updatePowerupScanButton();
        updateGpsCoordinatesDisplay();
        stopReloadVoiceReminder();
        stopInactivityVoiceReminder();
        stopFlagSiren();
        setPlayingShotsCounter(false);
        if (!leaveOnly) Globals.getInstance().clearBalancedRoundState();
        updateTeamAssignmentScanButton();
        mJoinedFromGameInvite = false;
        clearCombatFeedback();
        resetTeamRespawnQrState();
        // An explicit departure retires this lobby relationship. A completed
        // round returns to the same listener and calibrated TCP connections.
        boolean ownsPeerHost = mIsServer || mPeerHostCreationPending || mPeerUdpServerStarting;
        if (mIsServer && mTcpServer != null)
            mTcpServer.clearScheduledStart();
        mHasSynchronizedStart = false;
        mSynchronizedStartAt = 0;
        mSynchronizedEndAt = 0;
        mSynchronizedRoundID = 0;
        mLocalRoundStartedAt = -1;
        mLocalGameStartAt = 0;
        resetPowerups(true);
        mStartGameTimer = false;
        mPeerOrderedEndPending = mPeerOrderedEndDelivered = false;
        mPeerOrderedEndTeam = 0;
        mPeerOrderedEndOutcome = null;
        resetClientRoundReportWait();
        resetGameStartCountdownSpeech();
        if (retainLobby && !mIsServer && mTcpClient != null)
            mTcpClient.finishRoundToLobby(mActivePeerRoundToken);
        mActivePeerRoundToken = null;
        if (Globals.getInstance().mTournamentMode)
            Globals.getInstance().applyTournamentRules();
        applyBossWeaponRole();
        mFiringModeButton.setVisibility(View.VISIBLE);
        mStartGameButton.setVisibility(View.VISIBLE);
        mPlayerSettingsButton.setVisibility(View.VISIBLE);
        if (mUseNetwork) {
            if (retainLobby) {
                if (mUDPListenerService != null)
                    mUDPListenerService.finishRoundToLobby(mIsServer);
                mResumePeerHostSince = -1;
                mLobbyTarget = Globals.getInstance().mServerIP;
                mLobbyConnectionDeadline = SystemClock.elapsedRealtime() + SharedLobby.CONNECTION_TIMEOUT_MS;
                mLobbyJoined = mIsServer || mTcpClient.hasLobbyConnection();
                if (mIsServer)
                    mTcpServer.sendAllGameInfo(TcpServer.SEND_ALL);
            } else {
                if (mUDPListenerService != null)
                    mUDPListenerService.stopListen();
                if (ownsPeerHost && mTcpServer != null) {
                    if (leaveOnly) mTcpServer.stopTcpServer();
                    else mTcpServer.cancelServer(true);
                }
                if (mTcpClient != null)
                    mTcpClient.stopTcpClient();
                mReady = false;
                mIsServer = false;
                setReady(false, !leaveOnly);
            }
            mPeerHostCreationPending = false;
            mPeerUdpServerStarting = false;
        }
        if (leaveOnly && mMatchSession.active()) saveMatchSession();
        hideWeaponDisconnect();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        disableGameLock();
        if (mSpawnTimer != null) {
            mSpawnTimer.cancel();
            mSpawnTimer = null;
        }
        if (mReloadTimer != null) {
            mReloadTimer.cancel();
            mReloadTimer = null;
        }
        mGameTimerRunning = false;
        if (mGameCountdownTimer != null) {
            mGameCountdownTimer.cancel();
            mGameCountdownTimer = null;
        }
        cancelShieldRegeneration();
        cancelHealthRegeneration();
        cancelRespawnShieldBoost();
        mStartGameButton.setVisibility(View.VISIBLE);
        mPlayerSettingsButton.setVisibility(View.VISIBLE);
        mTeamMinusButton.setVisibility(retainLobby ? View.INVISIBLE : View.VISIBLE);
        mTeamPlusButton.setVisibility(retainLobby ? View.INVISIBLE : View.VISIBLE);
        mEndGameButton.setVisibility(View.GONE);
        mEndNetworkGameButton.setVisibility(View.GONE);
        mEndNetworkGameButton.setText(R.string.end_game_button);
        mHitIV.setVisibility(View.GONE);
        mEliminatedTV.setVisibility(View.INVISIBLE);
        mEliminatedByTV.setVisibility(View.INVISIBLE);
        mSpawnInTV.setVisibility(View.GONE);
        displayAllNetworkingOptions(mUseNetwork);
        mUseNetworkingButton.setVisibility(View.VISIBLE);
        mHitPlayerIV.setVisibility(View.GONE);
        mHitPlayerNameTV.setVisibility(View.GONE);
        mShotsFiredIV.setVisibility(View.GONE);
        // The weapon still receives the disabled-state command after a round,
        // but that command is not a reload the player is waiting to complete.
        // Do not leave its indeterminate progress indicator running on the
        // finished-round screen.
        startReload(RELOADING_STATE_ELIMINATED);
        hideReloadProgress();
        mGameTimer.stop();
        mUseNetworkingButton.setVisibility(View.VISIBLE);
        mFiringModeButton.setVisibility(View.VISIBLE);
        mGameLimitButton.setVisibility(View.VISIBLE);
        setNetworkMenu(retainLobby ? mIsServer ? NETWORK_TYPE_SERVING : NETWORK_TYPE_JOINED
                : NETWORK_TYPE_ENABLED);
        if (completedRound)
            announceRoundEnd(roundOutcome);
        renderLobby();
    }

    private void finishOutOfLives() {
        if (mUseNetwork) {
            if (isDedicatedServerConnection())
                mTcpClient.sendTCPMessage(TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_MESG + NetMsg.NETMSG_LEAVE);
            else if (mUDPListenerService != null)
                mUDPListenerService.announcePeerLeave();
            if (!mIsServer && mTcpClient != null) mTcpClient.quitGame();
            if (Globals.getInstance().mRoundRoster != null)
                Globals.getInstance().mRoundRoster.leave(Globals.getInstance().mPlayerID);
        }
        Toast.makeText(getApplicationContext(), getString(R.string.dialog_out_of_lives), Toast.LENGTH_LONG).show();
        Globals.getInstance().mLocalLobbyBenched = mUseNetwork;
        Globals.getInstance().mWaitingForLobbyRoundEnd = mUseNetwork;
        Globals.getInstance().mSittingOutRoundToken = mActivePeerRoundToken;
        endGame(true);
    }

    /* Sending to Command a packet with 10 00 80 00 PLAYER# then 15 more 00's sets the player ID.
       This works for initially setting the ID, but does not work consistently afterwards. You can
       consistently change the player ID by doing a reload procedure, but doing a reload without
       having previously set a team does not seem to work. We do a reload cycle before starting the
       game each time to ensure that the player starts on the right team and with full ammo. */
    private void setTeam() {
        if (Globals.getInstance().mPlayerID < 1 || Globals.getInstance().mPlayerID > Globals.MAX_PLAYER_ID) {
            Log.e(TAG, "Invalid player ID!");
            // A QR checkpoint can be the first team selection on a fresh
            // blaster, so still refresh the lobby controls for ID zero.
            displayCurrentTeam();
            return;
        }
        if (Globals.getInstance().mTournamentMode)
            Globals.getInstance().applyTournamentRules();
        applyBossWeaponRole();
        setPrimaryWeaponTeam();
        setSecondWeaponTeam();
        if (sharedPreferences != null) {
            SharedPreferences.Editor editor = sharedPreferences.edit();
            editor.putInt(PREF_PLAYER_ID, Globals.getInstance().mPlayerID);
            editor.putInt(PREF_GAME_MODE, Globals.getInstance().mGameMode);
            editor.apply();
        }
        displayCurrentTeam();
    }

    private void setPrimaryWeaponTeam() {
        if (!TEST_NETWORK && mBluetoothLeService != null && mCommandCharacteristic != null) {
            Log.d(TAG, "setting player ID to " + Globals.getInstance().mPlayerID);
            byte[] command = new byte[20];
            command[0] = mCommandID;
            mCommandID += COMMAND_ID_INCREMENT;
            command[2] = (byte) 0x80;
            command[4] = Globals.getInstance().mPlayerID;
            mCommandCharacteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            mBluetoothLeService.writeCharacteristic(mCommandCharacteristic, command);
            mPrimaryTeamCommandAt = SystemClock.elapsedRealtime();
        } else if (!TEST_NETWORK) {
            // Keep the selected/network-assigned ID in the UI and preferences
            // until a disconnected blaster is available to receive it.
            Log.d(TAG, "Saving player ID until the blaster command is available");
        }
    }

    private void setTeamFromLobby(boolean firstRoster) {
        Globals globals = Globals.getInstance();
        String assignment = globals.mPlayerID + "/" + globals.mGameMode + "/"
                + globals.calcNetworkTeam(globals.mPlayerID) + "/" + globals.mTournamentMode
                + "/" + globals.mBossMode + "/" + globals.mCaptureTheFlag + "/" + globals.mInfectionMode;
        if (!firstRoster && assignment.equals(mLobbyWeaponAssignment)) {
            // Balanced assignment presence can change the pending-team UI
            // without changing the ID or its computed network team.
            displayCurrentTeam();
            return;
        }
        // Other players' joins and clock-ready updates do not change this
        // blaster's assignment. Keep explicit setup/recovery setTeam() calls
        // independent, but do not replay gun commands for every roster refresh.
        setTeam();
        mLobbyWeaponAssignment = assignment;
    }

    private void applyServerAssignedPlayerID(byte assignedPlayerID) {
        if (assignedPlayerID <= 0 || !Globals.isValidPlayerID(assignedPlayerID)
                || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
            return;
        if (Globals.getInstance().mPlayerID == assignedPlayerID)
            return;
        Globals.getInstance().mPlayerID = assignedPlayerID;
        setTeam();
        Toast.makeText(getApplicationContext(), getString(R.string.player_id_reassigned,
                assignedPlayerID), Toast.LENGTH_SHORT).show();
    }

    private boolean networkOwnsPlayerID() {
        return mUseNetwork && (mReady || mIsServer || mLobbyJoined || mLobbyTakeoverPending
                || mMatchSession.active() || hasCommittedRound()
                || mTcpClient != null && mTcpClient.hasClientSession());
    }

    private void handleReportedGunPlayerID(byte playerID, boolean secondary) {
        if (secondary) {
            if (playerID != Globals.getInstance().mPlayerID
                    && SystemClock.elapsedRealtime() - mSecondaryTeamCommandAt > 2000)
                repairGunAssignment(true);
            return;
        }
        if (playerID < 0 || !Globals.isValidPlayerID(playerID)) return;
        boolean changed = mLastTeam != playerID;
        if (playerID > 0) mLastTeam = playerID;
        if (networkOwnsPlayerID()) {
            // The gun can still report its old ID while a host assignment is
            // being programmed. Telemetry must never move the admitted player
            // into another person's seat or change the reconnect identity.
            if (playerID != Globals.getInstance().mPlayerID
                    && SystemClock.elapsedRealtime() - mPrimaryTeamCommandAt > 2000)
                repairGunAssignment(false);
            return;
        }
        if (playerID == 0) return;
        if (changed || Globals.getInstance().mPlayerID != playerID) {
            Log.d(TAG, "Player ID changed to " + playerID);
            Globals.getInstance().mPlayerID = playerID;
            displayCurrentTeam();
        }
    }

    private void repairGunAssignment(boolean secondary) {
        if (secondary) setSecondWeaponTeam();
        else setPrimaryWeaponTeam();
        // Recoil applies an ID change most reliably through a reload cycle.
        // Repair only the affected gun, retaining the admitted network seat.
        if (Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING || mStartGameTimer
                || roundEndReportPending() || hasPowerup(Powerups.EMP) || hasPendingEmpReplay())
            return;
        if (secondary) {
            if (mSecondaryReloading == RELOADING_STATE_NONE)
                startSecondaryReload(RELOADING_STATE_STARTED);
        } else if (mReloading == RELOADING_STATE_NONE) {
            startReload();
        }
    }

    private void displayCurrentTeam() {
        if (Globals.getInstance().mPlayerID == 0) {
            mTeamTV.setText(R.string.no_team);
        } else if (mUseNetwork && Globals.getInstance().mGameMode != Globals.GAME_MODE_FFA) {
            mNetworkTeam = Globals.getInstance().calcNetworkTeam(Globals.getInstance().mPlayerID);
            if (Globals.getInstance().mInfectionMode) {
                mTeamLabelTV.setText(Globals.getInstance().isPlayerInfected(
                        Globals.getInstance().mPlayerID) ? R.string.infection_zombie_label
                        : R.string.infection_survivor_label);
                mTeamTV.setText(getString(R.string.network_team,
                        Globals.getInstance().mPlayerID));
                mTeamScoreLabelTV.setVisibility(View.VISIBLE);
                mTeamScoreTV.setVisibility(View.VISIBLE);
                updateTeamAssignmentScanButton();
                return;
            }
            if (Globals.getInstance().mBossMode) {
                mTeamLabelTV.setText(mNetworkTeam == 1 ? R.string.boss_team_label
                        : R.string.hunter_team_label);
                mTeamTV.setText(getString(R.string.network_team,
                        Globals.getInstance().mPlayerID));
                mTeamScoreLabelTV.setVisibility(View.VISIBLE);
                mTeamScoreTV.setVisibility(View.VISIBLE);
                updateTeamAssignmentScanButton();
                return;
            }
            int x = ((Globals.MAX_PLAYER_ID + 1) / 2);
            if (Globals.getInstance().mBalancedRandom
                    && !Globals.getInstance().mBalancedTeams.containsKey(Globals.getInstance().mPlayerID)) {
                mNetworkTeam = 0;
                mTeamLabelTV.setText(R.string.balanced_team_pending);
                mTeamTV.setText(getString(R.string.network_team, Globals.getInstance().mPlayerID));
                mTeamScoreLabelTV.setVisibility(View.INVISIBLE);
                mTeamScoreTV.setVisibility(View.INVISIBLE);
                updateTeamAssignmentScanButton();
                return;
            }
            if (Globals.getInstance().mBalancedRandom
                    && Globals.getInstance().mBalancedTeams.containsKey(Globals.getInstance().mPlayerID)) {
                mTeamLabelTV.setText(getString(R.string.team_number_label, mNetworkTeam));
                mTeamTV.setText(getString(R.string.network_team, Globals.getInstance().mPlayerID));
                mTeamScoreLabelTV.setVisibility(View.VISIBLE);
                mTeamScoreTV.setVisibility(View.VISIBLE);
                updateTeamAssignmentScanButton();
                return;
            }
            if (Globals.getInstance().mGameMode == Globals.GAME_MODE_2TEAMS) {
                if (Globals.getInstance().mPlayerID > x)
                    mNetworkTeam = 2;
            } else {
                x = ((Globals.MAX_PLAYER_ID + 1) / 4);
                if (Globals.getInstance().mPlayerID > 3 * x)
                    mNetworkTeam = 4;
                else if (Globals.getInstance().mPlayerID > 2 * x)
                    mNetworkTeam = 3;
                else if (Globals.getInstance().mPlayerID > x)
                    mNetworkTeam = 2;
            }
            int player = (Globals.getInstance().mPlayerID - (byte)(x * (mNetworkTeam - 1)));
            mTeamLabelTV.setText(getString(R.string.team_number_label, mNetworkTeam));
            mTeamTV.setText(getString(R.string.network_team, player));
            mTeamScoreLabelTV.setVisibility(View.VISIBLE);
            mTeamScoreTV.setVisibility(View.VISIBLE);
        } else {
            mTeamLabelTV.setText(R.string.team_label);
            String teamStr = "" + Globals.getInstance().mPlayerID;
            mTeamTV.setText(teamStr);
            mTeamScoreLabelTV.setVisibility(View.INVISIBLE);
            mTeamScoreTV.setVisibility(View.INVISIBLE);
        }
        updateTeamAssignmentScanButton();
    }

    /** Event restrictions still permit a host-validated join from an idle phone. */
    private boolean isEventModeLateTeamQrJoinAvailable() {
        Globals globals = Globals.getInstance();
        return mUseNetwork && mCommunicating && mCommandCharacteristic != null
                && networkServicesReady() && !hasCommittedRound() && !mLobbyTakeoverPending
                && globals.mRequestedJoinTeam == 0
                && globals.mGameState == Globals.GAME_STATE_NONE
                && (globals.mLobbyRoundActive || globals.mWaitingForLobbyRoundEnd);
    }

    /** A team QR is a lobby selection, never an in-round identity change. */
    private boolean isTeamAssignmentScanAvailable() {
        Globals globals = Globals.getInstance();
        if (mUseNetwork && !mLobbyTakeoverPending && globals.mRequestedJoinTeam == 0
                && globals.mGameState == Globals.GAME_STATE_NONE
                && (globals.mLobbyRoundActive || globals.mWaitingForLobbyRoundEnd)) return true;
        if (isBalancedQrCheckInPending())
            return true;
        return mUseNetwork && !mLobbyTakeoverPending
                && !globals.mLobbyRoundActive
                && !globals.mBalancedRandom && globals.mGameState == Globals.GAME_STATE_NONE
                && getCurrentNetworkTeamCount() > 0;
    }

    private boolean isCtfScanAvailable() {
        Globals globals = Globals.getInstance();
        return mUseNetwork && globals.mCaptureTheFlag && !mStartGameTimer
                && globals.mGameState == Globals.GAME_STATE_RUNNING;
    }

    private boolean isBalancedQrCheckInPending() {
        Globals globals = Globals.getInstance();
        return mUseNetwork && mReady && globals.mBalancedRandom && globals.mBalancedRequireQr
                && globals.mBalancedGamePrepared
                && globals.mGameState == Globals.GAME_STATE_NONE
                && globals.mBalancedTeams.containsKey(globals.mPlayerID)
                && !globals.mBalancedCheckedIn.contains(globals.mPlayerID);
    }

    private int getCurrentNetworkTeamCount() {
        int gameMode = Globals.getInstance().mGameMode;
        if (gameMode == Globals.GAME_MODE_2TEAMS)
            return Globals.GAME_MODE_2TEAMS;
        if (gameMode == Globals.GAME_MODE_4TEAMS)
            return Globals.GAME_MODE_4TEAMS;
        return 0;
    }

    private void updateTeamAssignmentScanButton() {
        Globals globals = Globals.getInstance();
        if (globals.mBalancedRandom && !globals.mBalancedGamePrepared
                && globals.mGameState == Globals.GAME_STATE_NONE) {
            mTeamAssignmentQrOpenWhenResumed = false;
            if (mTeamAssignmentQrScannerActive)
                hideQrScanner();
        }
        if (mTeamQrScanButton == null)
            return;
        boolean ctfScan = isCtfScanAvailable();
        boolean available = ctfScan || isTeamAssignmentScanAvailable();
        // A connected lobby shows the server address beside Network. Put its
        // check-in control beside the cone setting, or below Network when
        // a dedicated host hides player-controlled settings.
        boolean balancedCheckIn = !ctfScan && available && mReady
                && Globals.getInstance().mBalancedRandom;
        RelativeLayout.LayoutParams params = (RelativeLayout.LayoutParams) mTeamQrScanButton.getLayoutParams();
        params.removeRule(RelativeLayout.END_OF);
        params.removeRule(RelativeLayout.ALIGN_BASELINE);
        params.removeRule(RelativeLayout.BELOW);
        params.removeRule(RelativeLayout.ALIGN_PARENT_START);
        params.removeRule(RelativeLayout.CENTER_HORIZONTAL);
        if (ctfScan) {
            params.addRule(RelativeLayout.BELOW, R.id.health_pb);
            params.addRule(RelativeLayout.CENTER_HORIZONTAL);
        } else if (balancedCheckIn && mFiringModeButton.getVisibility() != View.VISIBLE) {
            params.addRule(RelativeLayout.BELOW, R.id.use_network_button);
            params.addRule(RelativeLayout.ALIGN_PARENT_START);
        } else {
            int anchor = balancedCheckIn ? R.id.firing_mode_button : R.id.use_network_button;
            params.addRule(RelativeLayout.END_OF, anchor);
            params.addRule(RelativeLayout.ALIGN_BASELINE, anchor);
        }
        mTeamQrScanButton.setLayoutParams(params);
        mTeamQrScanButton.setText(ctfScan ? getString(R.string.ctf_scan_button) : balancedCheckIn
                ? getString(R.string.balanced_check_in_button, Globals.getInstance().calcNetworkTeam(
                Globals.getInstance().mPlayerID)) : getString(R.string.team_qr_scan_button));
        mTeamQrScanButton.setVisibility(available ? View.VISIBLE : View.GONE);
        mTeamQrScanButton.setEnabled(available);
        if (isBalancedQrCheckInPending())
            startRespawnQrVoiceReminder();
        else if (!isTeamQrRespawnActive())
            stopRespawnQrVoiceReminder();
    }

    /**
     * Choose an unoccupied blaster identity inside the requested team. The host
     * still makes the final reservation during discovery, so a stale lobby view
     * cannot introduce a duplicate player ID.
     */
    private byte findAvailablePlayerIDForTeam(int requestedTeam) {
        Globals globals = Globals.getInstance();
        int teamCount = getCurrentNetworkTeamCount();
        if (requestedTeam < 1 || requestedTeam > teamCount)
            return Globals.INVALID_PLAYER_ID;

        int playersPerTeam = (Globals.MAX_PLAYER_ID + 1) / teamCount;
        int firstPlayerID = (requestedTeam - 1) * playersPerTeam + 1;
        int lastPlayerID = Math.min(Globals.MAX_PLAYER_ID, firstPlayerID + playersPerTeam - 1);
        if (globals.mBossMode || globals.mInfectionMode) {
            firstPlayerID = requestedTeam == 1 ? Globals.BOSS_PLAYER_ID : Globals.BOSS_PLAYER_ID + 1;
            lastPlayerID = requestedTeam == 1 ? Globals.BOSS_PLAYER_ID : Globals.MAX_PLAYER_ID;
        }
        boolean[] occupiedPlayerIDs = new boolean[Globals.MAX_PLAYER_ID + 1];
        Globals.getmTeamIPMapSemaphore();
        try {
            if (globals.mTeamIPMap != null) {
                for (Byte playerID : globals.mTeamIPMap.keySet()) {
                    if (playerID != null && playerID != globals.mPlayerID && playerID > 0 && Globals.isValidPlayerID(playerID))
                        occupiedPlayerIDs[playerID] = true;
                }
            }
        } finally {
            globals.mTeamIPMapSemaphore.release();
        }

        int currentPlayerID = globals.mPlayerID;
        if (currentPlayerID >= firstPlayerID && currentPlayerID <= lastPlayerID
                && !occupiedPlayerIDs[currentPlayerID])
            return (byte) currentPlayerID;
        for (int playerID = firstPlayerID; playerID <= lastPlayerID; playerID++) {
            if (!occupiedPlayerIDs[playerID])
                return (byte) playerID;
        }
        return Globals.INVALID_PLAYER_ID;
    }

    /** Assign the team encoded by an existing printed respawn QR checkpoint. */
    private boolean assignTeamFromQrCode(String contents) {
        if (!isTeamAssignmentScanAvailable()
                || eventControlsRestricted() && !isEventModeLateTeamQrJoinAvailable()) {
            hideQrScanner();
            return false;
        }
        int checkpointTeam = Globals.getRespawnTeamFromQrCode(contents);
        if (checkpointTeam == 0) {
            Toast.makeText(getApplicationContext(), R.string.respawn_qr_invalid, Toast.LENGTH_SHORT).show();
            scheduleQrDecoder();
            return false;
        }
        Globals globals = Globals.getInstance();
        if (globals.mLobbyRoundActive || globals.mWaitingForLobbyRoundEnd) {
            return joinRunningGameFromTeamQr(checkpointTeam);
        }
        if (globals.mBalancedRandom && mReady) {
            int assignedTeam = globals.calcNetworkTeam(globals.mPlayerID);
            if (checkpointTeam != assignedTeam) {
                Toast.makeText(getApplicationContext(), getString(R.string.balanced_wrong_team,
                        assignedTeam), Toast.LENGTH_SHORT).show();
                scheduleQrDecoder();
                return false;
            }
            if (mIsServer && mTcpServer != null)
                mTcpServer.checkInBalancedHost();
            else if (mTcpClient != null)
                mTcpClient.sendBalancedCheckIn();
            hideQrScanner();
            Toast.makeText(getApplicationContext(), getString(R.string.balanced_checked_in,
                    assignedTeam), Toast.LENGTH_SHORT).show();
            return true;
        }
        if (checkpointTeam > getCurrentNetworkTeamCount()) {
            Toast.makeText(getApplicationContext(), getString(R.string.team_qr_unavailable_team,
                    checkpointTeam), Toast.LENGTH_SHORT).show();
            scheduleQrDecoder();
            return false;
        }
        byte assignedPlayerID = findAvailablePlayerIDForTeam(checkpointTeam);
        if (assignedPlayerID == Globals.INVALID_PLAYER_ID) {
            Toast.makeText(getApplicationContext(), R.string.team_qr_no_available_player,
                    Toast.LENGTH_SHORT).show();
            scheduleQrDecoder();
            return false;
        }

        InetAddress lobbyHost = mReady ? globals.mServerIP : null;
        boolean rejoin = mReady && !mIsServer && assignedPlayerID != globals.mPlayerID;
        if (rejoin && mTcpClient != null) {
            mTcpClient.leaveServer();
            mTcpClient.stopTcpClient();
        }
        globals.mLobbyAutoAssign = false;
        Globals.getInstance().mPlayerID = assignedPlayerID;
        setTeam();
        if (mIsServer && mTcpServer != null)
            mTcpServer.sendAllGameInfo(TcpServer.SEND_ALL);
        else if (rejoin && lobbyHost != null)
            joinLobbyTakeover(new Intent().putExtra(UDPListenerService.INTENT_SERVERIP,
                    lobbyHost.getHostAddress()));
        hideQrScanner();
        Toast.makeText(getApplicationContext(), getString(R.string.team_qr_assigned, checkpointTeam,
                assignedPlayerID), Toast.LENGTH_SHORT).show();
        return true;
    }

    private boolean joinRunningGameFromTeamQr(int team) {
        if (!mCommunicating || mCommandCharacteristic == null || !networkServicesReady()) {
            Toast.makeText(this, R.string.lobby_gun_missing, Toast.LENGTH_LONG).show();
            hideQrScanner();
            return false;
        }
        SharedLobby.Host host = mSharedLobby.best(SystemClock.elapsedRealtime());
        if (host == null || !host.playing || !allowsMatchHost(host.address)) {
            Toast.makeText(this, R.string.lobby_searching, Toast.LENGTH_SHORT).show();
            scheduleQrDecoder();
            return false;
        }
        hideQrScanner();
        mTcpClient.quitGame();
        if (mIsServer || mPeerHostCreationPending) mTcpServer.stopTcpServer();
        mIsServer = mPeerHostCreationPending = mPeerUdpServerStarting = false;
        mLobbyJoined = false;
        Globals.getInstance().mRequestedJoinTeam = team;
        Globals.getInstance().mLobbyAutoAssign = false;
        mReady = true;
        mLobbyTarget = host.address;
        mLobbyConnectionDeadline = SystemClock.elapsedRealtime() + SharedLobby.CONNECTION_TIMEOUT_MS;
        mLobbyTakeoverPending = mUDPListenerService.joinServerAfterHostTakeover(host.address);
        if (!mLobbyTakeoverPending) {
            Globals.getInstance().mRequestedJoinTeam = 0;
            mReady = false;
            Toast.makeText(this, R.string.error_join, Toast.LENGTH_SHORT).show();
        }
        mLobbyNotice = getString(R.string.lobby_joining);
        setReady(false);
        renderLobby();
        return mLobbyTakeoverPending;
    }

    private void startReload() { startReload(RELOADING_STATE_STARTED); }

    private void hideReloadProgress() {
        if (mReloadBar != null)
            mReloadBar.setVisibility(View.GONE);
        if (mShotsRemainingTV != null)
            mShotsRemainingTV.setVisibility(isDualGunMode() ? View.INVISIBLE : View.VISIBLE);
        updateSecondGunControls();
    }

    private static RelativeLayout.LayoutParams copyRelativeLayoutParams(View view) {
        if (view == null || !(view.getLayoutParams() instanceof RelativeLayout.LayoutParams))
            return null;
        return new RelativeLayout.LayoutParams(
                (RelativeLayout.LayoutParams) view.getLayoutParams());
    }

    private static void restoreRelativeLayoutParams(View view,
                                                    RelativeLayout.LayoutParams original) {
        if (view != null && original != null)
            view.setLayoutParams(new RelativeLayout.LayoutParams(original));
    }

    private void updatePlayingHudLayout(boolean playing) {
        if (!playing) {
            restoreRelativeLayoutParams(mShotsRemainingLabelTV, mLobbyShotsLabelLayoutParams);
            restoreRelativeLayoutParams(mShotsRemainingTV, mLobbyShotsLayoutParams);
            restoreRelativeLayoutParams(mReloadBar, mLobbyReloadLayoutParams);
            restoreRelativeLayoutParams(mHealthLabelTV, mLobbyHealthLabelLayoutParams);
            restoreRelativeLayoutParams(mRecoilLabelTV, mLobbyRecoilLabelLayoutParams);
            restoreRelativeLayoutParams(mRecoilModeTV, mLobbyRecoilLayoutParams);
            return;
        }

        boolean dualGunMode = isDualGunMode();
        if (dualGunMode) {
            restoreRelativeLayoutParams(mShotsRemainingLabelTV, mLobbyShotsLabelLayoutParams);
            restoreRelativeLayoutParams(mShotsRemainingTV, mLobbyShotsLayoutParams);
            restoreRelativeLayoutParams(mReloadBar, mLobbyReloadLayoutParams);
            restoreRelativeLayoutParams(mRecoilLabelTV, mLobbyRecoilLabelLayoutParams);
            restoreRelativeLayoutParams(mRecoilModeTV, mLobbyRecoilLayoutParams);
        } else {
            RelativeLayout.LayoutParams label = new RelativeLayout.LayoutParams(
                    mLobbyShotsLabelLayoutParams);
            label.addRule(RelativeLayout.CENTER_HORIZONTAL, RelativeLayout.TRUE);
            label.setMarginStart(0);
            label.leftMargin = 0;
            mShotsRemainingLabelTV.setLayoutParams(label);

            RelativeLayout.LayoutParams shots = new RelativeLayout.LayoutParams(
                    mLobbyShotsLayoutParams);
            shots.addRule(RelativeLayout.CENTER_HORIZONTAL, RelativeLayout.TRUE);
            shots.setMarginStart(0);
            shots.leftMargin = 0;
            mShotsRemainingTV.setLayoutParams(shots);

            RelativeLayout.LayoutParams reload = new RelativeLayout.LayoutParams(
                    mLobbyReloadLayoutParams);
            reload.addRule(RelativeLayout.CENTER_HORIZONTAL, RelativeLayout.TRUE);
            reload.setMarginStart(0);
            reload.leftMargin = 0;
            mReloadBar.setLayoutParams(reload);

            RelativeLayout.LayoutParams recoilLabel = new RelativeLayout.LayoutParams(
                    mLobbyRecoilLabelLayoutParams);
            recoilLabel.removeRule(RelativeLayout.CENTER_HORIZONTAL);
            recoilLabel.addRule(RelativeLayout.ALIGN_PARENT_START, RelativeLayout.TRUE);
            recoilLabel.setMarginStart(mLobbyShotsLabelLayoutParams.getMarginStart());
            recoilLabel.leftMargin = mLobbyShotsLabelLayoutParams.leftMargin;
            mRecoilLabelTV.setLayoutParams(recoilLabel);

            RelativeLayout.LayoutParams recoil = new RelativeLayout.LayoutParams(
                    mLobbyRecoilLayoutParams);
            recoil.removeRule(RelativeLayout.CENTER_HORIZONTAL);
            recoil.addRule(RelativeLayout.ALIGN_PARENT_START, RelativeLayout.TRUE);
            recoil.setMarginStart(mLobbyShotsLayoutParams.getMarginStart());
            recoil.leftMargin = mLobbyShotsLayoutParams.leftMargin;
            mRecoilModeTV.setLayoutParams(recoil);
        }

        RelativeLayout.LayoutParams health = new RelativeLayout.LayoutParams(
                mLobbyHealthLabelLayoutParams);
        health.removeRule(RelativeLayout.BELOW);
        health.addRule(RelativeLayout.BELOW,
                dualGunMode ? R.id.boss_ammo_row : R.id.shots_remaining_tv);
        mHealthLabelTV.setLayoutParams(health);
    }

    private void setPlayingShotsCounter(boolean playing) {
        if (mShotsRemainingTV == null)
            return;
        if (playing)
            mShotsRemainingTV.setTextSize(TypedValue.COMPLEX_UNIT_SP, PLAYING_SHOTS_TEXT_SIZE_SP);
        else if (mLobbyShotsTextSizePx > 0)
            mShotsRemainingTV.setTextSize(TypedValue.COMPLEX_UNIT_PX, mLobbyShotsTextSizePx);
        updatePlayingHudLayout(playing);
    }

    /* Initial reload command that tells the tagger not to shoot anymore (or maybe it just sets the
       remaining shot counter to 0). It also sets the tagger in what I guess is status 0x03 instead
       of the usual 0x02. The command format is F0 00 02 00 PLAYER_ID and then 0 filled to the end. */
    private void startReload(int reloadStatus) {
        startReload(reloadStatus, true);
    }

    private void startReload(int reloadStatus, boolean includeSecondary) {
        boolean roundStart = reloadStatus == RELOADING_STATE_ROUND_START;
        boolean superseding = reloadStatus == RELOADING_STATE_ELIMINATED || roundStart;
        if (superseding && includeSecondary)
            startSecondaryReload(reloadStatus);
        if (!superseding && mReloading != RELOADING_STATE_NONE)
            return;
        clearReloadRecovery(false);
        mOrdinaryReload = reloadStatus == RELOADING_STATE_STARTED;
        // Elimination must supersede even a refill whose acknowledgement is in flight.
        if (superseding) {
            stopReloadVoiceReminder();
            if (mReloadTimer != null) {
                mReloadTimer.cancel();
                mReloadTimer = null;
            }
            mPendingReloadCommand = null;
            mReloading = RELOADING_STATE_ELIMINATED;
        }
        if (mCommandCharacteristic == null || mBluetoothLeService == null) {
            updateSecondGunControls();
            return;
        }
        mReloading = reloadStatus;
        if (roundStart) {
            mCountdownPrimaryReloadAttempts++;
            mCountdownPrimaryReloadRetryAt = SystemClock.elapsedRealtime()
                    + COUNTDOWN_RELOAD_RETRY_MS;
        }
        mShotsRemainingTV.setVisibility(View.INVISIBLE);
        mReloadBar.setVisibility(isDualGunMode() ? View.GONE : View.VISIBLE);
        updateSecondGunControls();
        byte[] command = new byte[20];
        command[0] = mCommandID;
        mCommandID += COMMAND_ID_INCREMENT;
        command[2] = (byte)0x02;
        command[4] = Globals.getInstance().mPlayerID;
        //command[5] = WEAPON_PROFILE; // changing profiles during the first stage of reload doesn't really do anything since the blaster can't shoot in this state anyway
        mCommandCharacteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        mPendingReloadCommand = command.clone();
        mBluetoothLeService.writeCharacteristic(mCommandCharacteristic, command);
    }

    /* Second stage of the reload commands which tells the tagger how many shots to load and allows
       it to shoot again. Command format is 00 00 04 00 PLAYER_ID 00 SHOT_COUNT and then 0 filled. */
    private void finishReload() {
        finishReload(false);
    }

    private void finishReload(boolean respawn) {
        boolean roundStart = mReloading == RELOADING_STATE_ROUND_START;
        if (roundEndReportPending() || hasPowerup(Powerups.EMP) || hasPendingEmpReplay()
                || (mReloading != RELOADING_STATE_STARTED
                    && mReloading != RELOADING_STATE_ELIMINATED && !roundStart)
                || mCommandCharacteristic == null || mBluetoothLeService == null
                || (Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING
                    && !(roundStart && isInitialRoundCountdown()))
                || (roundStart && mPendingReloadCommand != null))
            return;
        mReloading = RELOADING_STATE_FINISHING;
        cancelReloadWriteRetry(false);
        mEmptyTriggerCount = 0;
        updateSecondGunControls();
        Log.d(TAG, "Finishing reload");
        byte[] command = new byte[20];
        command[0] = mCommandID;
        mCommandID += COMMAND_ID_INCREMENT;
        command[2] = (byte)0x04;
        command[4] = Globals.getInstance().mPlayerID;
        command[5] = WEAPON_PROFILE;
        command[6] = (byte) activeMagazineSize();
        mCommandCharacteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        if (respawn)
            mGunHitHistory[0].onRespawnRefill(command[0], SystemClock.elapsedRealtime());
        mPendingReloadCommand = command.clone();
        mBluetoothLeService.writeCharacteristic(mCommandCharacteristic, command);
    }

    private boolean isInitialRoundCountdown() {
        return mStartGameTimer
                && Globals.getInstance().mGameState == Globals.GAME_STATE_ELIMINATED;
    }

    /** Retry only failed preparation; a loaded or in-flight gun is left alone. */
    private void prepareRoundStartReloads() {
        if (!isInitialRoundCountdown() || gameStartRemaining() == 0)
            return;
        finishUnblockedReloads();
        long now = SystemClock.elapsedRealtime();
        if (mReloading == RELOADING_STATE_ELIMINATED && mPendingReloadCommand == null
                && mCountdownPrimaryReloadAttempts < COUNTDOWN_RELOAD_MAX_ATTEMPTS
                && now >= mCountdownPrimaryReloadRetryAt) {
            // Reloads normally disable both guns on elimination. A retry must
            // not interrupt the other gun's successful countdown preparation.
            startPrimaryRoundStartReload();
        }
        if (isLocalBoss() && mSecondaryReloading == RELOADING_STATE_ELIMINATED
                && mSecondaryPendingReloadCommand == null
                && mCountdownSecondaryReloadAttempts < COUNTDOWN_RELOAD_MAX_ATTEMPTS
                && now >= mCountdownSecondaryReloadRetryAt)
            startSecondaryReload(RELOADING_STATE_ROUND_START);
    }

    private void startPrimaryRoundStartReload() {
        // startReload() intentionally cascades elimination/round setup to gun 2.
        // Bypass that cascade for a primary-only reconnect/retry.
        startReload(RELOADING_STATE_ROUND_START, false);
    }

    /** A transient block must not strand a reload whose configured wait finished. */
    private void finishUnblockedReloads() {
        if (mReloading == RELOADING_STATE_ROUND_START && mPendingReloadCommand == null)
            finishReload();
        else if (mReloading == RELOADING_STATE_STARTED && mReloadWaitFinished
                && mReloadTimer == null && mPendingReloadCommand == null)
            finishReload();
        if (isLocalBoss() && mSecondaryReloading == RELOADING_STATE_ROUND_START
                && mSecondaryPendingReloadCommand == null)
            finishSecondaryReload();
        else if (isLocalBoss() && mSecondaryReloading == RELOADING_STATE_STARTED
                && mSecondaryReloadWaitFinished && mSecondaryReloadTimer == null
                && mSecondaryPendingReloadCommand == null)
            finishSecondaryReload();
    }

    private void cancelReloadWriteRetry(boolean secondary) {
        Runnable retry = secondary ? mSecondaryReloadWriteRetry : mReloadWriteRetry;
        if (retry != null) mWeaponPairingHandler.removeCallbacks(retry);
        if (secondary) {
            mSecondaryReloadWriteRetry = null;
            mSecondaryReloadWriteRetries = 0;
        } else {
            mReloadWriteRetry = null;
            mReloadWriteRetries = 0;
        }
    }

    private void clearReloadRecovery(boolean secondary) {
        cancelReloadWriteRetry(secondary);
        if (secondary) {
            mSecondaryOrdinaryReload = false;
            mSecondaryReloadWaitFinished = false;
        } else {
            mOrdinaryReload = false;
            mReloadWaitFinished = false;
        }
    }

    /** Retry this failed stage, preserving the normal wait and the other gun. */
    private boolean retryReloadWrite(boolean secondary, byte[] failed) {
        BluetoothLeService service = secondary ? mSecondaryBluetoothLeService : mBluetoothLeService;
        BluetoothGattCharacteristic characteristic = secondary
                ? mSecondaryCommandCharacteristic : mCommandCharacteristic;
        int state = secondary ? mSecondaryReloading : mReloading;
        boolean ordinary = secondary ? mSecondaryOrdinaryReload : mOrdinaryReload;
        if (!ordinary || Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING
                || roundEndReportPending() || hasPowerup(Powerups.EMP) || hasPendingEmpReplay()
                || service == null || characteristic == null || !service.isConnected()
                || (state != RELOADING_STATE_STARTED && state != RELOADING_STATE_FINISHING))
            return false;
        if ((secondary ? mSecondaryReloadWriteRetry : mReloadWriteRetry) != null)
            return true;
        int retries = secondary ? mSecondaryReloadWriteRetries : mReloadWriteRetries;
        if (retries >= RELOAD_WRITE_MAX_RETRIES)
            return false;
        if (secondary) mSecondaryReloadWriteRetries++;
        else mReloadWriteRetries++;
        Runnable retry = new Runnable() {
            @Override public void run() {
                if ((secondary ? mSecondaryReloadWriteRetry : mReloadWriteRetry) != this)
                    return;
                byte[] pending = secondary ? mSecondaryPendingReloadCommand : mPendingReloadCommand;
                if (!Arrays.equals(pending, failed)
                        || service != (secondary ? mSecondaryBluetoothLeService : mBluetoothLeService)
                        || characteristic != (secondary ? mSecondaryCommandCharacteristic : mCommandCharacteristic)
                        || state != (secondary ? mSecondaryReloading : mReloading)) {
                    if (secondary) mSecondaryReloadWriteRetry = null;
                    else mReloadWriteRetry = null;
                    return;
                }
                // Host events can arrive just before their UI broadcast. Wait
                // for that event instead of enabling a gun ahead of an EMP/end.
                if (roundEndReportPending() || hasPendingEmpReplay()) {
                    mWeaponPairingHandler.postDelayed(this, RELOAD_WRITE_RETRY_MS);
                    return;
                }
                if (secondary) mSecondaryReloadWriteRetry = null;
                else mReloadWriteRetry = null;
                if (Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING
                        || hasPowerup(Powerups.EMP) || !service.isConnected()
                        || isFinishing() || isDestroyed()) {
                    abandonReloadWrite(secondary);
                    return;
                }
                byte[] command = failed.clone();
                // A fresh ID also avoids a gun treating a retry as a duplicate.
                command[0] = secondary ? mSecondaryCommandID : mCommandID;
                if (command[0] == failed[0]) command[0] += COMMAND_ID_INCREMENT;
                if (secondary) {
                    mSecondaryCommandID = (byte) (command[0] + COMMAND_ID_INCREMENT);
                    mSecondaryPendingReloadCommand = command.clone();
                } else {
                    mCommandID = (byte) (command[0] + COMMAND_ID_INCREMENT);
                    mPendingReloadCommand = command.clone();
                }
                characteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                service.writeCharacteristic(characteristic, command);
            }
        };
        if (secondary) mSecondaryReloadWriteRetry = retry;
        else mReloadWriteRetry = retry;
        mWeaponPairingHandler.postDelayed(retry, RELOAD_WRITE_RETRY_MS);
        return true;
    }

    private void abandonReloadWrite(boolean secondary) {
        mGunHitHistory[secondary ? 1 : 0].cancelRefill();
        clearReloadRecovery(secondary);
        int state = Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING
                ? RELOADING_STATE_NONE : RELOADING_STATE_ELIMINATED;
        if (secondary) {
            mSecondaryPendingReloadCommand = null;
            mSecondaryReloading = state;
        } else {
            mPendingReloadCommand = null;
            mReloading = state;
            if (state == RELOADING_STATE_NONE) hideReloadProgress();
        }
        updateSecondGunControls();
    }

    /** Before its second kill, damage to Infection's original zombie drains ammunition. */
    private void drainOriginalZombieAmmo(int damagePoints) {
        if (!isOriginalZombieProtected() || damagePoints <= 0)
            return;
        int remaining = Math.max(0, (mLastShotCount & 0xff) - damagePoints);
        setShotsRemaining((byte) remaining);
        if (mCommandCharacteristic == null || mBluetoothLeService == null)
            return;
        byte[] command = new byte[20];
        command[0] = mCommandID;
        mCommandID += COMMAND_ID_INCREMENT;
        command[2] = (byte) 0x04;
        command[4] = Globals.getInstance().mPlayerID;
        command[5] = WEAPON_PROFILE;
        command[6] = (byte) remaining;
        mCommandCharacteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        mBluetoothLeService.writeCharacteristic(mCommandCharacteristic, command);
    }

    private long activeReloadTime() {
        long reloadTime = Math.max(0L, Globals.getInstance().mReloadTime);
        return hasOriginalZombieFastReload() ? reloadTime / 5L : reloadTime;
    }

    private long remainingReloadWait(Intent completed, long reloadTime) {
        long wait = Math.max(0L, reloadTime);
        long completedAt = completed.getLongExtra(BluetoothLeService.EXTRA_COMPLETED_AT, 0L);
        long now = SystemClock.elapsedRealtime();
        if (completedAt > 0L && completedAt <= now)
            wait = Math.max(0L, wait - (now - completedAt));
        return wait;
    }

    private void setShotsRemaining(byte shotsRemaining) {
        String shotsRemainingStr = "" + (shotsRemaining & 0xff);
        mShotsRemainingTV.setText(shotsRemainingStr);
        mLastShotCount = shotsRemaining;
        updateSecondGunControls();
        if ((shotsRemaining & 0xff) == 0
                && Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING)
            startReloadVoiceReminder();
        else
            stopReloadVoiceReminder();
        publishPeerRuntimeState();
    }

    private boolean isTeamQrRespawnEnabled() {
        return Globals.getInstance().mRespawnQrEnabled && isTeamRespawnEnabled();
    }

    private boolean isTeamRespawnEnabled() {
        Globals globals = Globals.getInstance();
        if (!mUseNetwork || mStartGameTimer
                || (globals.mGameMode != Globals.GAME_MODE_2TEAMS
                && globals.mGameMode != Globals.GAME_MODE_4TEAMS))
            return false;
        int team = globals.calcNetworkTeam(globals.mPlayerID);
        return team >= 1 && team <= Globals.GAME_MODE_4TEAMS;
    }

    private boolean isTeamQrRespawnActive() {
        return mRespawnQrTeam >= 1 && Globals.getInstance().mGameState == Globals.GAME_STATE_ELIMINATED
                && isTeamQrRespawnEnabled();
    }

    private void updateSpawnCountdown(long millisUntilFinished, boolean synchronizedCountdown,
                                      boolean teamQrRespawn) {
        if (mSpawnInTV == null)
            return;
        long seconds = Math.max(0, (millisUntilFinished + 999) / 1000);
        if (synchronizedCountdown) {
            mSpawnInTV.setText(getString(R.string.game_start_countdown, seconds));
        } else if (teamQrRespawn) {
            mSpawnInTV.setText(getString(R.string.respawn_qr_wait_label, seconds / 60,
                    seconds % 60, mRespawnQrTeam));
        } else if (isTeamRespawnEnabled()) {
            mSpawnInTV.setText(getString(R.string.respawn_timer_wait_label, seconds / 60, seconds % 60));
        } else {
            mSpawnInTV.setText(getString(R.string.spawn_in_label, seconds));
        }
    }

    private final BarcodeCallback mRespawnQrBarcodeCallback = new BarcodeCallback() {
        @Override
        public void barcodeResult(BarcodeResult result) {
            if (result == null)
                return;
            if (mTeamAssignmentQrScannerActive)
                assignTeamFromQrCode(result.getText());
            else if (mCtfQrScannerActive)
                handleCtfQrCode(result.getText());
            else if (mRespawnQrScannerActive)
                handleRespawnQrCode(result.getText());
        }

        @Override
        public void possibleResultPoints(List<ResultPoint> resultPoints) {
            // The embedded view draws its own finder feedback.
        }
    };

    private boolean isQrScannerActive() {
        return mRespawnQrScannerActive || mTeamAssignmentQrScannerActive || mCtfQrScannerActive;
    }

    private boolean isPowerupScanAvailable() {
        return Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING
                && !mStartGameTimer && !roundEndReportPending()
                && !hasPowerup(Powerups.EMP)
                && PowerupQrProgress.isValidRequiredCount(
                        Globals.getInstance().mPowerupQrRequired)
                && mPowerupQrProgress.canUnlockAnother(
                        effectivePowerupRequired());
    }

    private int effectivePowerupRequired() {
        Globals globals = Globals.getInstance();
        int base = globals.mPowerupQrRequired;
        com.simplecoil.protocol.RoundRoster roster = globals.mRoundRoster;
        if (!mUseNetwork || roster == null || !PowerupQrProgress.isValidRequiredCount(base)) return base;
        boolean teams = globals.mGameMode != Globals.GAME_MODE_FFA;
        int own = teams ? globals.calcNetworkTeam(globals.mPlayerID) : globals.mPlayerID & 255;
        Map<Integer, Integer> scores = new HashMap<>();
        if (teams) for (int team = 1; team <= 4; team++)
            scores.put(team, roster.archivedScore(team, globals.mCaptureTheFlag));
        for (int id = 1; id <= 32; id++) {
            com.simplecoil.protocol.RoundRoster.Member member = roster.seat(id);
            if (member == null) continue;
            int key = teams ? globals.calcNetworkTeam((byte) id) : id;
            int points = globals.mCaptureTheFlag ? member.captures : member.kills;
            scores.put(key, (int) Math.min(Integer.MAX_VALUE, (long) scores.getOrDefault(key, 0) + points));
        }
        int best = 0;
        for (Map.Entry<Integer, Integer> score : scores.entrySet())
            if (score.getKey() != own) best = Math.max(best, score.getValue());
        return Powerups.effectiveRequired(base, scores.getOrDefault(own, 0), best);
    }

    private void updatePowerupScanButton() {
        if (mUseNetwork && Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING) {
            JSONObject snapshot = mIsServer && mTcpServer != null ? mTcpServer.powerupAuthoritySnapshot()
                    : mTcpClient == null ? null : mTcpClient.powerupAuthoritySnapshot();
            hostConfirmedPowerupScans(snapshot);
        }
        boolean available = isPowerupScanAvailable();
        if (!available)
            hidePowerupQrScanner();
        if (mPowerupScanButton != null) {
            mPowerupScanButton.setVisibility(available ? View.VISIBLE : View.GONE);
            if (available)
                mPowerupScanButton.setText(getString(R.string.powerup_scan_progress,
                        mPowerupQrProgress.progressCount(
                                effectivePowerupRequired()),
                        effectivePowerupRequired()));
        }
        updatePowerupSettingsButton();
    }

    private void grantRandomPowerup() {
        if (roundEndReportPending() || Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING
                || Globals.getInstance().mPowerupQrRequired == 0)
            return;
        int mask = mPowerupQrProgress.scannedMask();
        int life = currentDeathCount();
        if (mUseNetwork) {
            mPowerupRequestPending = true;
            retryPowerupRequest();
        } else {
            int id = Math.max(1, Globals.getInstance().mPlayerID & 255);
            Map<Integer, Integer> teams = new HashMap<>();
            teams.put(id, 0);
            Map<Integer, Integer> scores = new HashMap<>();
            scores.put(id, mScore);
            Set<Integer> alive = new LinkedHashSet<>();
            alive.add(id);
            mSoloPowerupAuthority.setPlayerLife(id, life);
            Powerups.Grant grant = mSoloPowerupAuthority.request(id, life, mask,
                    Globals.getInstance().mPowerupQrRequired, 0, teams, scores, alive,
                    SystemClock.elapsedRealtime(), mPowerupRandom);
            if (grant != null) applyPowerupGrant(grant, false);
        }
    }

    private final Runnable mPowerupRequestRetry = this::retryPowerupRequest;

    private void retryPowerupRequest() {
        mPowerupHandler.removeCallbacks(mPowerupRequestRetry);
        if (!mPowerupRequestPending || !mUseNetwork || mStartGameTimer
                || Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING
                || !PowerupQrProgress.isValidRequiredCount(Globals.getInstance().mPowerupQrRequired)) return;
        JSONObject state = mIsServer && mTcpServer != null ? mTcpServer.powerupAuthoritySnapshot()
                : mTcpClient == null ? null : mTcpClient.powerupAuthoritySnapshot();
        if (hostConfirmedPowerupScans(state)) {
            mPowerupRequestPending = false;
            return;
        }
        if (mIsServer && mTcpServer != null)
            mTcpServer.requestHostPowerup(mPowerupQrProgress.scannedMask(), currentDeathCount());
        else if (mTcpClient != null)
            mTcpClient.requestPowerup(mPowerupQrProgress.scannedMask(), currentDeathCount());
        if (mPowerupRequestPending)
            mPowerupHandler.postDelayed(mPowerupRequestRetry, 2000);
    }

    private boolean hostConfirmedPowerupScans(JSONObject snapshot) {
        if (snapshot == null || !android.text.TextUtils.equals(mActivePeerRoundToken,
                snapshot.optString(TcpServer.JSON_ROUND_TOKEN))) return false;
        JSONObject state = snapshot.optJSONObject("powerupstate");
        JSONArray players = state == null ? null : state.optJSONArray("players");
        if (players == null) return false;
        int mask = mPowerupQrProgress.scannedMask();
        for (int n = 0; n < players.length(); n++) {
            JSONObject player = players.optJSONObject(n);
            if (player != null && player.optInt("id", 0) == (Globals.getInstance().mPlayerID & 255)
                    && player.optInt("life", -1) == currentDeathCount()) {
                mPowerupQrProgress.syncHostProgress(player.optInt("mask", 0), player.optInt("spent", 0));
                return (player.optInt("mask", 0) & mask) == mask
                        && player.optInt("required", 0) == effectivePowerupRequired()
                        && mPowerupQrProgress.progressCount(effectivePowerupRequired()) < effectivePowerupRequired();
            }
        }
        return false;
    }

    private boolean hasPowerup(int kind) {
        return kind > 0 && kind < mPowerupUntil.length
                && mPowerupUntil[kind] > SystemClock.elapsedRealtime();
    }

    private int activeMagazineSize() {
        return hasPowerup(Powerups.FULL_AUTO_90) ? 90 : Globals.getInstance().mFullReload & 255;
    }

    private void receivePowerup(Intent intent) {
        if (!mUseNetwork || mActivePeerRoundToken == null
                || !mActivePeerRoundToken.equals(intent.getStringExtra(NetMsg.INTENT_ROUND_TOKEN))) return;
        int[] targets = intent.getIntArrayExtra(NetMsg.INTENT_POWERUP_TARGETS);
        int[] lives = intent.getIntArrayExtra(NetMsg.INTENT_POWERUP_LIVES);
        if (targets == null || lives == null || targets.length != lives.length) return;
        String sourceOwner = intent.getStringExtra(NetMsg.INTENT_POWERUP_SOURCE_IDENTITY);
        if (sourceOwner == null || !sourceOwner.equals(powerupSeatOwner(
                intent.getIntExtra(NetMsg.INTENT_POWERUP_SOURCE, 0)))) return;
        boolean processed = applyPowerupGrant(new Powerups.Grant(intent.getLongExtra(NetMsg.INTENT_POWERUP_ID, 0),
                intent.getIntExtra(NetMsg.INTENT_POWERUP_SOURCE, 0),
                intent.getIntExtra(NetMsg.INTENT_POWERUP_SOURCE_LIFE, -1),
                intent.getIntExtra(NetMsg.INTENT_POWERUP_KIND, 0), targets, lives,
                intent.getLongExtra(NetMsg.INTENT_POWERUP_EXPIRES, 0),
                intent.getIntExtra(NetMsg.INTENT_POWERUP_COST, 0)),
                intent.getBooleanExtra(NetMsg.INTENT_POWERUP_SNAPSHOT, false), sourceOwner);
        long id = intent.getLongExtra(NetMsg.INTENT_POWERUP_ID, 0);
        if (processed) {
            if (mIsServer && mTcpServer != null) mTcpServer.acknowledgePowerup(id);
            else if (mTcpClient != null) mTcpClient.acknowledgePowerup(id);
        }
    }

    private boolean applyPowerupGrant(Powerups.Grant grant, boolean snapshot) {
        return applyPowerupGrant(grant, snapshot, grant == null ? null : powerupSeatOwner(grant.source));
    }

    private boolean applyPowerupGrant(Powerups.Grant grant, boolean snapshot, String sourceOwner) {
        if (grant == null || grant.targets == null || grant.targetLives == null
                || grant.targets.length != grant.targetLives.length || grant.targets.length > 32
                || grant.source < 1 || grant.source > 32 || grant.sourceLife < 0) return false;
        int kind = grant.kind;
        if (roundEndReportPending() || Globals.getInstance().mGameState == Globals.GAME_STATE_NONE || mStartGameTimer
                || Globals.getInstance().mPowerupQrRequired == 0
                || grant.id <= 0 || grant.expiresAt <= SystemClock.elapsedRealtime()
                || PowerupPresentation.name(kind) == 0) return false;
        if (sourceOwner != null && !sourceOwner.equals(powerupSeatOwner(grant.source))) return false;
        if (!mSeenPowerupGrants.add(grant.id)) return true;
        // Bound dedup memory across a long match; authority snapshots retain only 64 active grants.
        if (mSeenPowerupGrants.size() > 1024)
            mSeenPowerupGrants.remove(mSeenPowerupGrants.iterator().next());
        if (kind == Powerups.DOUBLE_DAMAGE) {
            mPowerupDoubleDamage.put(grant.source, grant);
            mPowerupDoubleDamageOwners.put(grant.source, sourceOwner);
        }
        int id = Math.max(1, Globals.getInstance().mPlayerID & 255);
        if (!mUseNetwork && grant.source == id && grant.sourceLife == currentDeathCount())
            mPowerupQrProgress.consumeReward(grant.scanCost);
        boolean target = false;
        for (int i = 0; i < grant.targets.length; i++)
            if (grant.targets[i] == id && grant.targetLives[i] == currentDeathCount()) target = true;
        if (target && Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING) {
            if (kind == Powerups.HEAL_TEAM && !snapshot) {
                mHealth = Globals.getInstance().mFullHealth;
                cancelHealthRegeneration();
            } else if (kind == Powerups.DAMAGE_TEAM && !snapshot) {
                applyPowerupDamage(grant.source,
                        Math.max(1, (Globals.getInstance().mFullHealth + 3) / 4));
            } else if (kind == Powerups.AIRSTRIKE && !snapshot) {
                applyStationaryAirstrike(grant.source);
            } else if (!Powerups.isInstant(kind)) {
                mPowerupUntil[kind] = Math.max(mPowerupUntil[kind], grant.expiresAt);
                if (kind == Powerups.SHIELD_PLAYER || kind == Powerups.SHIELD_TEAM) {
                    mPowerupShieldBonus = Math.max(mPowerupShieldBonus,
                            Math.max(1, (Globals.getInstance().mFullShields + 1) / 2));
                    mShieldBar.setMax(Globals.getInstance().mFullShields
                            + mRespawnShieldBonus + mPowerupShieldBonus);
                } else if (kind == Powerups.FULL_AUTO || kind == Powerups.FULL_AUTO_90) {
                    if (mPowerupSavedShotMode < 0) mPowerupSavedShotMode = mCurrentShotMode;
                    setShotMode(Globals.SHOT_MODE_FULL_AUTO);
                    if (kind == Powerups.FULL_AUTO_90) refillPowerupMagazine();
                } else if (kind == Powerups.EMP) {
                    if (mEmpSavedPrimaryAmmo < 0) {
                        mEmpSavedPrimaryAmmo = mLastShotCount & 255;
                        mEmpSavedSecondaryAmmo = mSecondaryLastShotCount & 255;
                    }
                    startReload(RELOADING_STATE_ELIMINATED);
                    if (mPowerupEmpOverlay != null) {
                        mPowerupEmpOverlay.setVisibility(View.VISIBLE);
                        mPowerupEmpOverlay.startAnimation(AnimationUtils.loadAnimation(this, R.anim.fadeout));
                    }
                }
                mPowerupHandler.removeCallbacks(mPowerupExpiryTick);
                mPowerupHandler.postDelayed(mPowerupExpiryTick, 100);
            }
            updateVitalStatBars();
            mShotsRemainingLabelTV.setText(getString(R.string.shots_remaining_label,
                    activeMagazineSize(), -Globals.getInstance().mDamage));
            publishPeerRuntimeState();
        }
        if (grant.source == id && grant.sourceLife == currentDeathCount()
                && !snapshot && Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING) {
            mPowerupHandler.removeCallbacks(mPowerupRequestRetry);
            JSONObject snapshotState = mIsServer && mTcpServer != null ? mTcpServer.powerupAuthoritySnapshot()
                    : mTcpClient == null ? null : mTcpClient.powerupAuthoritySnapshot();
            mPowerupRequestPending = mUseNetwork && !hostConfirmedPowerupScans(snapshotState);
            if (mPowerupRequestPending) mPowerupHandler.postDelayed(mPowerupRequestRetry, 2000);
            mPowerupRevealQueue.addLast(kind);
            showNextPowerupReward();
        }
        updatePowerupScanButton();
        return true;
    }

    private void showNextPowerupReward() {
        if (mPowerupRevealCurrent != 0 || mPowerupRevealQueue.isEmpty()) return;
        mPowerupRevealCurrent = mPowerupRevealQueue.removeFirst();
        final int kind = mPowerupRevealCurrent;
        Runnable announce = () -> {
            speakRoundVoicePrompt(PowerupPresentation.voice(kind));
            mPowerupRevealCurrent = 0;
            showNextPowerupReward();
        };
        if (mPowerupRoulette != null && mActivityResumed)
            mPowerupRoulette.showReward(getString(PowerupPresentation.name(kind)), announce);
        else announce.run();
    }

    private void refillPowerupMagazine() {
        if (hasPowerup(Powerups.EMP) || Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING) return;
        startReload(RELOADING_STATE_ELIMINATED);
        finishReload();
        finishSecondaryReload();
    }

    /** Restore/cap ammunition without rewarding an EMP victim with a free refill. */
    private void programPowerupAmmo(int shots, boolean secondary) {
        BluetoothLeService service = secondary ? mSecondaryBluetoothLeService : mBluetoothLeService;
        BluetoothGattCharacteristic characteristic = secondary ? mSecondaryCommandCharacteristic : mCommandCharacteristic;
        if (roundEndReportPending() || service == null || characteristic == null || hasPowerup(Powerups.EMP)
                || Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING) return;
        boolean ordinaryRefill = secondary
                ? mSecondaryOrdinaryReload && mSecondaryReloading == RELOADING_STATE_FINISHING
                : mOrdinaryReload && mReloading == RELOADING_STATE_FINISHING;
        clearReloadRecovery(secondary);
        // Expiring the larger magazine replaces an ordinary refill with a
        // capped one. That replacement still belongs to the player's reload.
        if (secondary) mSecondaryOrdinaryReload = ordinaryRefill;
        else mOrdinaryReload = ordinaryRefill;
        byte[] command = new byte[20];
        command[0] = secondary ? mSecondaryCommandID : mCommandID;
        if (secondary) mSecondaryCommandID += COMMAND_ID_INCREMENT;
        else mCommandID += COMMAND_ID_INCREMENT;
        command[2] = 0x04;
        command[4] = Globals.getInstance().mPlayerID;
        command[5] = WEAPON_PROFILE;
        command[6] = (byte) Math.max(0, Math.min(activeMagazineSize(), shots));
        if (secondary) {
            mSecondaryReloading = RELOADING_STATE_FINISHING;
            mSecondaryPendingReloadCommand = command.clone();
        } else {
            mReloading = RELOADING_STATE_FINISHING;
            mPendingReloadCommand = command.clone();
        }
        characteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        service.writeCharacteristic(characteristic, command);
    }

    /** Expiry must not replace an ordinary reload or use its disabled telemetry as ammo. */
    private void capPowerupMagazine(boolean secondary) {
        int reloadState = secondary ? mSecondaryReloading : mReloading;
        if (reloadState == RELOADING_STATE_STARTED || reloadState == RELOADING_STATE_ELIMINATED)
            return;
        int shots;
        if (reloadState == RELOADING_STATE_FINISHING) {
            byte[] pending = secondary ? mSecondaryPendingReloadCommand : mPendingReloadCommand;
            if (pending == null || pending.length <= 6 || pending[2] != 0x04) return;
            shots = pending[6] & 255;
        } else {
            shots = (secondary ? mSecondaryLastShotCount : mLastShotCount) & 255;
        }
        if (shots > activeMagazineSize()) programPowerupAmmo(shots, secondary);
    }

    private final Runnable mPowerupExpiryTick = new Runnable() {
        @Override public void run() {
            boolean empWasActive = mPowerupUntil[Powerups.EMP] != 0;
            boolean largeMagazineWasActive = mPowerupUntil[Powerups.FULL_AUTO_90] != 0;
            boolean shieldWasActive = mPowerupUntil[Powerups.SHIELD_PLAYER] != 0
                    || mPowerupUntil[Powerups.SHIELD_TEAM] != 0;
            long now = SystemClock.elapsedRealtime();
            boolean active = false;
            for (int i = 1; i < mPowerupUntil.length; i++) {
                if (mPowerupUntil[i] <= now) mPowerupUntil[i] = 0;
                active |= mPowerupUntil[i] != 0;
            }
            if (!hasPowerup(Powerups.SHIELD_PLAYER) && !hasPowerup(Powerups.SHIELD_TEAM)
                    && shieldWasActive) {
                mPowerupShieldBonus = 0;
                mShieldBar.setMax(Globals.getInstance().mFullShields + mRespawnShieldBonus);
                updateVitalStatBars();
                publishPeerRuntimeState();
            }
            if (!hasPowerup(Powerups.FULL_AUTO) && !hasPowerup(Powerups.FULL_AUTO_90)
                    && mPowerupSavedShotMode >= 0) {
                int original = mPowerupSavedShotMode;
                mPowerupSavedShotMode = -1;
                setShotMode(original);
            }
            boolean empJustExpired = empWasActive && !hasPowerup(Powerups.EMP);
            if (empJustExpired) {
                if (mPowerupEmpOverlay != null) {
                    mPowerupEmpOverlay.clearAnimation();
                    mPowerupEmpOverlay.setVisibility(View.GONE);
                }
                programPowerupAmmo(mEmpSavedPrimaryAmmo, false);
                programPowerupAmmo(mEmpSavedSecondaryAmmo, true);
                mEmpSavedPrimaryAmmo = mEmpSavedSecondaryAmmo = -1;
            }
            if (largeMagazineWasActive && !hasPowerup(Powerups.FULL_AUTO_90)) {
                // EMP's saved-ammo restoration already applies the new capacity.
                // A second write here would replace it with the gun's locked zero.
                if (!empJustExpired) {
                    capPowerupMagazine(false);
                    capPowerupMagazine(true);
                }
                mShotsRemainingLabelTV.setText(getString(R.string.shots_remaining_label,
                        activeMagazineSize(), -Globals.getInstance().mDamage));
            }
            if (active) mPowerupHandler.postDelayed(this, 100);
        }
    };

    private void resetPowerups(boolean roundEnded) {
        mPowerupHandler.removeCallbacksAndMessages(null);
        mPowerupRequestPending = false;
        mPowerupRevealQueue.clear();
        mPowerupRevealCurrent = 0;
        Arrays.fill(mPowerupUntil, 0);
        mPowerupShieldBonus = 0;
        mEmpSavedPrimaryAmmo = mEmpSavedSecondaryAmmo = -1;
        if (mShieldBar != null) {
            mShieldBar.setMax(Globals.getInstance().mFullShields + mRespawnShieldBonus);
            updateVitalStatBars();
        }
        if (mPowerupRoulette != null) mPowerupRoulette.cancel();
        if (mPowerupEmpOverlay != null) {
            mPowerupEmpOverlay.clearAnimation();
            mPowerupEmpOverlay.setVisibility(View.GONE);
        }
        if (mPowerupSavedShotMode >= 0) {
            int original = mPowerupSavedShotMode;
            mPowerupSavedShotMode = -1;
            setShotMode(original);
        }
        if (roundEnded) {
            mPowerupDoubleDamage.clear();
            mPowerupDoubleDamageOwners.clear();
            mSeenPowerupGrants.clear();
            mSoloPowerupAuthority.resetRound();
        } else {
            int localId = Globals.getInstance().mPlayerID & 255;
            mPowerupDoubleDamage.remove(localId);
            mPowerupDoubleDamageOwners.remove(localId);
        }
    }

    private void applyPowerupDamage(int source, int points) {
        if (hasRespawnProtection() || hasPowerup(Powerups.INVULNERABLE)) return;
        if (isOriginalZombieProtected()) drainOriginalZombieAmmo(points);
        else {
            takeDamage(-points);
            if (mHealth <= 0) handlePlayerElimination((byte) source);
        }
        if (Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING)
            showIncomingHitFeedback((byte) source, 0);
    }

    private void applyStationaryAirstrike(int source) {
        Globals globals = Globals.getInstance();
        int localId = globals.mPlayerID & 255;
        long now = SystemClock.elapsedRealtime();
        // The host targets living enemies; check faction locally as well and
        // never turn missing GPS evidence into an automatic elimination.
        if (mHealth <= 0 || source == localId
                || globals.mGameState != Globals.GAME_STATE_RUNNING || mStartGameTimer
                || (globals.mGameMode != Globals.GAME_MODE_FFA
                        && globals.calcNetworkTeam((byte) source) == globals.calcNetworkTeam(globals.mPlayerID))
                || !hasReliableInactivityGps(now) || !mStationaryGpsTracker.isStationary(now)
                || hasPowerup(Powerups.INVULNERABLE) || isOriginalZombieProtected())
            return;
        // An airstrike is lethal through every shield buffer. Keep the usual
        // death generation, score credit, respawn, and network repair paths.
        long damage = (long) Math.max(0, mHealth) + Math.max(0, mShield)
                + Math.max(0, mRespawnShieldBonus) + Math.max(0, mPowerupShieldBonus);
        applyPowerupDamage(source, (int) Math.min(Integer.MAX_VALUE, damage));
        if (mHealth <= 0 && globals.mGameState != Globals.GAME_STATE_NONE)
            speakRoundVoicePrompt(R.string.powerup_airstrike_eliminated_voice);
    }

    /** Every lethal hit, including a team damage reward, follows the same life/score path. */
    private void handlePlayerElimination(byte attacker) {
        if (roundEndReportPending()) return;
        int lifeBefore = currentDeathCount();
        mRoundStreaks.onDeath();
        if (mUseNetwork && !mStartGameTimer) {
            if (mIsServer && mTcpServer != null)
                mTcpServer.reportLocalRoundDeath(attacker & 0xff, lifeBefore);
            else if (mTcpClient != null)
                mTcpClient.reportRoundElimination(attacker & 0xff, lifeBefore);
        }
        mPowerupQrProgress.reset();
        mKillStreakVoice.resetStreak();
        resetGameStartCountdownSpeech();
        vibrateOnHit();
        playSound(R.raw.eliminated);
        if (mHasLivesLimit)
            mEliminationCount = Math.max(0, boundedCounter(mEliminationCount, Globals.MAX_SCOREBOARD_VALUE) - 1);
        else mEliminationCount = incrementCounter(mEliminationCount, Globals.MAX_SCOREBOARD_VALUE);
        mEliminationCountTV.setText(String.valueOf(mEliminationCount));
        publishPeerRuntimeState();
        boolean outOfLives = mHasLivesLimit && mEliminationCount <= 0;
        if (!outOfLives)
            startSpawn(mUseNetwork ? Globals.getInstance().getPlayerName(attacker) : "");
        else resetPowerups(false);
        if (mUseNetwork && attacker > 0 && attacker != Globals.getInstance().mPlayerID
                && (Globals.getInstance().mGameMode == Globals.GAME_MODE_FFA
                || Globals.getInstance().calcNetworkTeam(attacker)
                != Globals.getInstance().calcNetworkTeam(Globals.getInstance().mPlayerID))) {
            if (!isDedicatedServerConnection() && mUDPListenerService != null)
                mUDPListenerService.publishPeerElimination(attacker);
        }
        if (outOfLives) finishOutOfLives();
    }

    private final BarcodeCallback mPowerupQrBarcodeCallback = new BarcodeCallback() {
        @Override
        public void barcodeResult(BarcodeResult result) {
            if (!mPowerupQrScannerActive || !isPowerupScanAvailable())
                return;
            PowerupQrProgress.ScanResult scan = mPowerupQrProgress.scan(
                    result == null ? null : result.getText(),
                    effectivePowerupRequired());
            if (scan == PowerupQrProgress.ScanResult.INVALID) {
                Toast.makeText(FullscreenActivity.this, R.string.powerup_scan_invalid,
                        Toast.LENGTH_SHORT).show();
                mPowerupQrScanner.postDelayed(() -> {
                    if (mPowerupQrScannerActive && mActivityResumed
                            && isPowerupScanAvailable() && !isFinishing() && !isDestroyed())
                        mPowerupQrScanner.decodeSingle(mPowerupQrBarcodeCallback);
                }, 800);
                return;
            }
            hidePowerupQrScanner();
            if (scan == PowerupQrProgress.ScanResult.DUPLICATE) {
                Toast.makeText(FullscreenActivity.this, R.string.powerup_scan_duplicate,
                        Toast.LENGTH_SHORT).show();
                return;
            }
            updatePowerupScanButton();
            grantRandomPowerup(); // The host awards only earned distinct-code thresholds.
            if (scan != PowerupQrProgress.ScanResult.UNLOCKED)
                Toast.makeText(FullscreenActivity.this, getString(R.string.powerup_scan_progress,
                        mPowerupQrProgress.progressCount(
                                effectivePowerupRequired()),
                        effectivePowerupRequired()), Toast.LENGTH_SHORT).show();
        }

        @Override
        public void possibleResultPoints(List<ResultPoint> resultPoints) { }
    };

    private void openPowerupQrScanner() {
        if (AdbUpdateReceiver.held()) return;
        if (!isPowerupScanAvailable() || isQrScannerActive()
                || isFinishing() || isDestroyed())
            return;
        if (!mActivityResumed) {
            mPowerupQrOpenWhenResumed = true;
            return;
        }
        if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            Toast.makeText(this, R.string.error_camera_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            mPowerupQrOpenWhenResumed = true;
            requestPermissions(new String[]{Manifest.permission.CAMERA},
                    REQUEST_CODE_POWERUP_CAMERA_PERMISSION);
            return;
        }
        if (mPowerupQrScannerWindow == null || mPowerupQrScanner == null)
            return;
        mPowerupQrOpenWhenResumed = false;
        mPowerupQrScannerActive = true;
        if (mPowerupQrPrompt != null)
            mPowerupQrPrompt.setText(getString(R.string.powerup_qr_prompt,
                    mPowerupQrProgress.progressCount(effectivePowerupRequired()),
                    effectivePowerupRequired()));
        mPowerupQrScannerWindow.setVisibility(View.VISIBLE);
        resumePowerupQrScanner();
    }

    private void resumePowerupQrScanner() {
        if (!mPowerupQrScannerActive || !mActivityResumed || mPowerupQrScanner == null
                || isFinishing() || isDestroyed())
            return;
        if (!isPowerupScanAvailable()) {
            hidePowerupQrScanner();
            return;
        }
        try {
            mPowerupQrScanner.resume();
            mPowerupQrScanner.decodeSingle(mPowerupQrBarcodeCallback);
        } catch (RuntimeException e) {
            Log.w(TAG, "Unable to resume power-up QR scanner", e);
            hidePowerupQrScanner();
            Toast.makeText(this, R.string.error_camera_unavailable, Toast.LENGTH_SHORT).show();
        }
    }

    private void hidePowerupQrScanner() {
        mPowerupQrOpenWhenResumed = false;
        boolean wasActive = mPowerupQrScannerActive;
        mPowerupQrScannerActive = false;
        if (wasActive && mPowerupQrScanner != null) {
            try {
                mPowerupQrScanner.pause();
            } catch (RuntimeException e) {
                Log.w(TAG, "Unable to pause power-up QR scanner", e);
            }
        }
        if (mPowerupQrScannerWindow != null)
            mPowerupQrScannerWindow.setVisibility(View.GONE);
    }

    private void scheduleQrDecoder() {
        if (!isQrScannerActive() || !mActivityResumed || mRespawnQrScanner == null)
            return;
        mRespawnQrScanner.postDelayed(() -> {
            if (isQrScannerActive() && mActivityResumed && !isFinishing() && !isDestroyed()) {
                try {
                    mRespawnQrScanner.decodeSingle(mRespawnQrBarcodeCallback);
                } catch (RuntimeException e) {
                    Log.w(TAG, "Unable to start QR decoder", e);
                    hideQrScanner();
                    Toast.makeText(getApplicationContext(), R.string.error_camera_unavailable,
                            Toast.LENGTH_SHORT).show();
                }
            }
        }, 300);
    }

    private void resumeQrScanner() {
        if (!isQrScannerActive() || !mActivityResumed || mRespawnQrScanner == null
                || isFinishing() || isDestroyed())
            return;
        try {
            mRespawnQrScanner.resume();
            scheduleQrDecoder();
        } catch (RuntimeException e) {
            Log.w(TAG, "Unable to resume QR scanner", e);
            hideQrScanner();
            Toast.makeText(getApplicationContext(), R.string.error_camera_unavailable,
                    Toast.LENGTH_SHORT).show();
        }
    }

    private void openRespawnQrScanner() {
        if (AdbUpdateReceiver.held()) return;
        if (!isTeamQrRespawnActive() || mRespawnQrRequestPending || isFinishing() || isDestroyed())
            return;
        if (!mActivityResumed) {
            mRespawnQrOpenWhenResumed = true;
            return;
        }
        if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            Toast.makeText(getApplicationContext(), R.string.error_camera_unavailable,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            mRespawnQrOpenWhenResumed = true;
            requestPermissions(new String[]{Manifest.permission.CAMERA},
                    REQUEST_CODE_QR_CAMERA_PERMISSION);
            return;
        }
        if (mRespawnQrScannerOverlay == null || mRespawnQrScanner == null)
            return;
        hidePowerupQrScanner();
        if (mRespawnQrScannerPrompt != null)
            mRespawnQrScannerPrompt.setText(getString(R.string.respawn_qr_scanner_prompt,
                    mRespawnQrTeam));
        mRespawnQrOpenWhenResumed = false;
        mTeamAssignmentQrScannerActive = false;
        mCtfQrScannerActive = false;
        mTeamAssignmentQrOpenWhenResumed = false;
        if (mQrScannerCancelButton != null)
            mQrScannerCancelButton.setVisibility(View.GONE);
        mRespawnQrScannerOverlay.setVisibility(View.VISIBLE);
        mRespawnQrScannerActive = true;
        resumeQrScanner();
    }

    private void openTeamAssignmentQrScanner() {
        if (AdbUpdateReceiver.held()) return;
        if (eventControlsRestricted() && !isEventModeLateTeamQrJoinAvailable()) return;
        if (!isTeamAssignmentScanAvailable() || isFinishing() || isDestroyed())
            return;
        if (!mActivityResumed) {
            mTeamAssignmentQrOpenWhenResumed = true;
            return;
        }
        if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            Toast.makeText(getApplicationContext(), R.string.error_camera_unavailable,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            mTeamAssignmentQrOpenWhenResumed = true;
            requestPermissions(new String[]{Manifest.permission.CAMERA},
                    REQUEST_CODE_QR_CAMERA_PERMISSION);
            return;
        }
        if (mRespawnQrScannerOverlay == null || mRespawnQrScanner == null)
            return;
        hidePowerupQrScanner();
        if (mRespawnQrScannerPrompt != null)
            mRespawnQrScannerPrompt.setText(Globals.getInstance().mBalancedRandom && mReady
                    ? getString(R.string.balanced_scan_assigned_team, Globals.getInstance()
                    .calcNetworkTeam(Globals.getInstance().mPlayerID))
                    : getString(R.string.team_qr_scanner_prompt));
        mRespawnQrOpenWhenResumed = false;
        mRespawnQrScannerActive = false;
        mTeamAssignmentQrOpenWhenResumed = false;
        if (mQrScannerCancelButton != null)
            mQrScannerCancelButton.setVisibility(View.VISIBLE);
        mRespawnQrScannerOverlay.setVisibility(View.VISIBLE);
        mTeamAssignmentQrScannerActive = true;
        mCtfQrScannerActive = false;
        resumeQrScanner();
    }

    private void openCtfQrScanner() {
        if (AdbUpdateReceiver.held()) return;
        if (!isCtfScanAvailable() || isFinishing() || isDestroyed())
            return;
        if (!mActivityResumed) {
            mCtfQrOpenWhenResumed = true;
            return;
        }
        if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            Toast.makeText(this, R.string.error_camera_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            mCtfQrOpenWhenResumed = true;
            requestPermissions(new String[]{Manifest.permission.CAMERA},
                    REQUEST_CODE_QR_CAMERA_PERMISSION);
            return;
        }
        if (mRespawnQrScannerOverlay == null || mRespawnQrScanner == null)
            return;
        hidePowerupQrScanner();
        mRespawnQrScannerPrompt.setText(R.string.ctf_qr_prompt);
        mRespawnQrOpenWhenResumed = false;
        mTeamAssignmentQrOpenWhenResumed = false;
        mCtfQrOpenWhenResumed = false;
        mRespawnQrScannerActive = false;
        mTeamAssignmentQrScannerActive = false;
        mCtfQrScannerActive = true;
        if (mQrScannerCancelButton != null)
            mQrScannerCancelButton.setVisibility(View.VISIBLE);
        mRespawnQrScannerOverlay.setVisibility(View.VISIBLE);
        resumeQrScanner();
    }

    private void hideQrScanner() {
        mRespawnQrScannerActive = false;
        mTeamAssignmentQrScannerActive = false;
        mCtfQrScannerActive = false;
        mRespawnQrOpenWhenResumed = false;
        mTeamAssignmentQrOpenWhenResumed = false;
        mCtfQrOpenWhenResumed = false;
        if (mRespawnQrScanner != null) {
            try {
                mRespawnQrScanner.pause();
            } catch (RuntimeException e) {
                Log.w(TAG, "Unable to pause QR scanner", e);
            }
        }
        if (mRespawnQrScannerOverlay != null)
            mRespawnQrScannerOverlay.setVisibility(View.GONE);
        if (mQrScannerCancelButton != null)
            mQrScannerCancelButton.setVisibility(View.GONE);
    }

    private void resetTeamRespawnQrState() {
        stopRespawnQrVoiceReminder();
        hideQrScanner();
        mRespawnQrTeam = 0;
        mRespawnQrRequestPending = false;
    }

    private void handleRespawnQrCode(String contents) {
        if (!isTeamQrRespawnActive()) {
            hideQrScanner();
            return;
        }
        int checkpointTeam = Globals.getRespawnTeamFromQrCode(contents);
        if (checkpointTeam == 0) {
            Toast.makeText(getApplicationContext(), R.string.respawn_qr_invalid, Toast.LENGTH_SHORT).show();
            scheduleQrDecoder();
            return;
        }
        if (checkpointTeam != mRespawnQrTeam) {
            Toast.makeText(getApplicationContext(), Globals.getInstance().mInfectionMode
                            ? R.string.infection_wrong_base : R.string.respawn_qr_wrong_team,
                    Toast.LENGTH_SHORT).show();
            scheduleQrDecoder();
            return;
        }

        stopRespawnQrVoiceReminder();
        hideQrScanner();
        convertRespawningPlayerToZombie();
        if (isDedicatedServerConnection()) {
            mRespawnQrRequestPending = true;
            mTcpClient.sendTCPMessage(TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_MESG
                    + NetMsg.NETMSG_RESPAWNREQUEST, true);
            Toast.makeText(getApplicationContext(), R.string.respawn_qr_request_sent,
                    Toast.LENGTH_SHORT).show();
        } else {
            finishSpawn(false);
        }
    }

    private void convertRespawningPlayerToZombie() {
        Globals globals = Globals.getInstance();
        if (globals.mInfectionMode && !globals.isPlayerInfected(globals.mPlayerID)) {
            Globals.getInstance().setPlayerInfected(Globals.getInstance().mPlayerID, true);
            if (mUDPListenerService != null)
                mUDPListenerService.updatePeerInfectionState(true);
            displayCurrentTeam();
            Toast.makeText(getApplicationContext(), R.string.infection_converted,
                    Toast.LENGTH_LONG).show();
        }
    }

    private void handleCtfQrCode(String contents) {
        if (!isCtfScanAvailable()) {
            hideQrScanner();
            return;
        }
        int localTeam = Globals.getInstance().calcNetworkTeam(Globals.getInstance().mPlayerID);
        int flagTeam = Globals.getFlagTeamFromQrCode(contents);
        if (flagTeam != 0) {
            if (mCarriedFlagTeam != 0) {
                Toast.makeText(this, R.string.ctf_flag_unavailable, Toast.LENGTH_SHORT).show();
                scheduleQrDecoder();
                return;
            }
            if (flagTeam == localTeam) {
                Toast.makeText(this, R.string.ctf_wrong_flag, Toast.LENGTH_SHORT).show();
                scheduleQrDecoder();
                return;
            }
            if (mKnownFlagCarriers[flagTeam] != 0) {
                Toast.makeText(this, R.string.ctf_flag_unavailable, Toast.LENGTH_SHORT).show();
                scheduleQrDecoder();
                return;
            }
            hideQrScanner();
            mCarriedFlagTeam = flagTeam;
            publishCtfState();
            startFlagSiren();
            Toast.makeText(this, getString(R.string.ctf_flag_taken, flagTeam),
                    Toast.LENGTH_LONG).show();
            return;
        }
        int baseTeam = Globals.getRespawnTeamFromQrCode(contents);
        if (baseTeam != 0) {
            if (mCarriedFlagTeam == 0) {
                Toast.makeText(this, R.string.ctf_no_flag, Toast.LENGTH_SHORT).show();
                scheduleQrDecoder();
                return;
            }
            if (baseTeam != localTeam) {
                Toast.makeText(this, getString(R.string.ctf_wrong_base, localTeam),
                        Toast.LENGTH_SHORT).show();
                scheduleQrDecoder();
                return;
            }
            hideQrScanner();
            if (mUDPListenerService != null)
                mCtfCaptures = Math.max(mCtfCaptures,
                        mUDPListenerService.getLocalCtfCaptures());
            mCtfCaptures = Math.min(0xff, mCtfCaptures + 1);
            mCarriedFlagTeam = 0;
            mKnownCtfScores[localTeam] = Math.min(Globals.MAX_TEAM_SCOREBOARD_VALUE,
                    mKnownCtfScores[localTeam] + 1);
            mTeamScore = mKnownCtfScores[localTeam];
            mTeamScoreTV.setText(String.valueOf(mTeamScore));
            stopFlagSiren();
            publishCtfState();
            Toast.makeText(this, R.string.ctf_flag_captured, Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, R.string.ctf_invalid_qr, Toast.LENGTH_SHORT).show();
        scheduleQrDecoder();
    }

    /**
     * Count toward the absolute initial-start deadline instead of trusting the
     * duration captured when the timer was created. A solo start uses its local
     * deadline; network starts follow host-clock refinements on the next tick.
     */
    private void armSynchronizedSpawnTimer(final boolean notifyDedicatedHost) {
        final long initialDelay = gameStartRemaining();
        mSpawnTimer = new CountDownTimer(initialDelay, SYNCHRONIZED_COUNTDOWN_TICK_MS) {
            @Override
            public void onTick(long ignoredMillisUntilFinished) {
                if (mSpawnTimer != this || !mStartGameTimer
                        || Globals.getInstance().mGameState != Globals.GAME_STATE_ELIMINATED)
                    return;
                long remaining = gameStartRemaining();
                prepareRoundStartReloads();
                updateSpawnCountdown(remaining, true, false);
                announceGameStartCountdown(remaining);
                if (remaining == 0) {
                    mSpawnTimer = null;
                    cancel();
                    announceGameStartCountdown(0);
                    finishSpawn(notifyDedicatedHost);
                }
            }

            @Override
            public void onFinish() {
                if (mSpawnTimer != this || !mStartGameTimer
                        || Globals.getInstance().mGameState != Globals.GAME_STATE_ELIMINATED)
                    return;
                long remaining = gameStartRemaining();
                if (remaining > 0) {
                    // A clock refinement moved the target later than this
                    // timer's original duration.  Re-arm from the same shared
                    // target rather than starting an unrelated local delay.
                    mSpawnTimer = null;
                    updateSpawnCountdown(remaining, true, false);
                    announceGameStartCountdown(remaining);
                    armSynchronizedSpawnTimer(notifyDedicatedHost);
                    return;
                }
                mSpawnTimer = null;
                announceGameStartCountdown(0);
                finishSpawn(notifyDedicatedHost);
            }
        };
        mSpawnTimer.start();
    }

    private void startSpawn(String eliminatedBy) {
        mRespawnProtectionUntil = 0;
        clearIncomingHitFeedback();
        stopInactivityVoiceReminder();
        mPowerupQrProgress.reset();
        if (mSpawnTimer != null) {
            mSpawnTimer.cancel();
            mSpawnTimer = null;
        }
        if (mReloadTimer != null) {
            mReloadTimer.cancel();
            mReloadTimer = null;
        }
        cancelShieldRegeneration();
        cancelHealthRegeneration();
        cancelRespawnShieldBoost();
        Globals.getInstance().mGameState = Globals.GAME_STATE_ELIMINATED;
        resetPowerups(false);
        if (mCarriedFlagTeam != 0) {
            mCarriedFlagTeam = 0;
            stopFlagSiren();
            Toast.makeText(this, R.string.ctf_flag_lost, Toast.LENGTH_LONG).show();
            publishCtfState();
        }
        updateSecondGunControls();
        updatePowerupScanButton();
        publishPeerRuntimeState();
        updateTeamAssignmentScanButton();
        resetTeamRespawnQrState();
        mHitIV.setVisibility(View.GONE);
        mEliminatedTV.setVisibility(View.VISIBLE);
        mEliminatedByTV.setText(eliminatedBy);
        mEliminatedByTV.setVisibility(View.VISIBLE);
        final boolean gameStartCountdown = mStartGameTimer;
        final boolean teamQrRespawn = !gameStartCountdown && isTeamQrRespawnEnabled();
        if (gameStartCountdown) {
            resetGameStartCountdownSpeech();
            if (!mHasSynchronizedStart)
                mLocalGameStartAt = SystemClock.elapsedRealtime() + GameStartCountdown.DURATION_MS;
            mCountdownPrimaryReloadAttempts = 0;
            mCountdownSecondaryReloadAttempts = 0;
            mCountdownPrimaryReloadRetryAt = 0;
            mCountdownSecondaryReloadRetryAt = 0;
        }
        startReload(gameStartCountdown ? RELOADING_STATE_ROUND_START
                : RELOADING_STATE_ELIMINATED);
        if (teamQrRespawn)
            mRespawnQrTeam = Globals.getInstance().mInfectionMode ? 1
                    : Globals.getInstance().calcNetworkTeam(Globals.getInstance().mPlayerID);
        final long spawnDelay = gameStartCountdown
                ? gameStartRemaining()
                : Globals.respawnWaitSeconds(mUseNetwork, mStartGameTimer,
                        Globals.getInstance().mGameMode, Globals.getInstance().mRespawnTime,
                        Globals.getInstance().mHostCustomRules, Globals.getInstance().mRespawnQrEnabled) * 1000;
        final boolean notifyDedicatedHost = !mStartGameTimer && isDedicatedServerConnection();
        updateSpawnCountdown(spawnDelay, gameStartCountdown, teamQrRespawn);
        mSpawnInTV.setVisibility(View.VISIBLE);
        if (gameStartCountdown) {
            announceGameStartCountdown(spawnDelay);
            armSynchronizedSpawnTimer(notifyDedicatedHost);
        } else {
            mSpawnTimer = new CountDownTimer(spawnDelay, 999) {

                public void onTick(long millisUntilFinished) {
                    if (mSpawnTimer != this || Globals.getInstance().mGameState != Globals.GAME_STATE_ELIMINATED)
                        return;
                    updateSpawnCountdown(millisUntilFinished, false, teamQrRespawn);
                    playSound(R.raw.beep);
                }

                public void onFinish() {
                    if (mSpawnTimer != this || Globals.getInstance().mGameState != Globals.GAME_STATE_ELIMINATED)
                        return;
                    mSpawnTimer = null;
                    finishSpawn(notifyDedicatedHost);
                }
            };
            mSpawnTimer.start();
        }
        if (teamQrRespawn) {
            startRespawnQrVoiceReminder();
            openRespawnQrScanner();
        }
        renderLobby();
    }

    private void finishSpawn(boolean notifyDedicatedHost) {
        if (roundEndReportPending()) return;
        if (Globals.getInstance().mGameState != Globals.GAME_STATE_ELIMINATED)
            return;
        if (mSpawnTimer != null) {
            mSpawnTimer.cancel();
            mSpawnTimer = null;
        }
        final boolean startingGame = mStartGameTimer;
        if (!startingGame) convertRespawningPlayerToZombie();
        if (startingGame && !mHasSynchronizedStart) mLocalRoundStartedAt = SystemClock.elapsedRealtime();
        Log.d(TAG, "spawned!");
        resetTeamRespawnQrState();
        mEliminatedTV.setVisibility(View.INVISIBLE);
        mEliminatedTV.setText(R.string.eliminated_label);
        mEliminatedByTV.setVisibility(View.INVISIBLE);
        mSpawnInTV.setVisibility(View.GONE);
        resetVitalStatBars();
        BluetoothLeService.beginTelemetryLife();
        mRespawnProtectionUntil = startingGame ? 0 : SystemClock.elapsedRealtime() + RESPAWN_PROTECTION_MS;
        Globals.getInstance().mGameState = Globals.GAME_STATE_RUNNING;
        displayCurrentTeam();
        updateSecondGunControls();
        updateTeamAssignmentScanButton();
        if (!startingGame)
            startRespawnShieldBoost();
        publishPeerRuntimeState();
        playSound(R.raw.spawn);
        if (!startingGame) {
            // Only these refills mark a new life. Ordinary reloads, EMP
            // recovery and countdown preparation must not arm the echo filter.
            finishReload(true);
            finishSecondaryReload(true);
        } else {
            mEmptyTriggerCount = 0;
            mSecondaryEmptyTriggerCount = 0;
            finishUnblockedReloads();
            // Successful countdown preparation needs no write at GO. A failed
            // gun can recover, but do not replace an outstanding disable/refill.
            if (mReloading == RELOADING_STATE_ELIMINATED && mPendingReloadCommand == null)
                finishReload();
            if (mSecondaryReloading == RELOADING_STATE_ELIMINATED
                    && mSecondaryPendingReloadCommand == null)
                finishSecondaryReload();
        }
        if (notifyDedicatedHost && !startingGame && isDedicatedServerConnection()) {
            mTcpClient.sendTCPMessage(TcpServer.TCPMESSAGE_PREFIX + TcpServer.TCPPREFIX_MESG
                    + NetMsg.NETMSG_RESPAWNCOMPLETE, true);
        }
        if (startingGame) {
            mStartGameTimer = false;
            updateInGameEndControl();
            if (mHasSynchronizedStart ? mSynchronizedEndAt > 0
                    : (Globals.getInstance().mGameLimit & Globals.GAME_LIMIT_TIME) != 0) {
                if (!mGameTimerRunning) {
                    if (mHasSynchronizedStart)
                        startGameCountdownMillis(Math.max(0, mSynchronizedEndAt - SystemClock.elapsedRealtime()));
                    else
                        startGameCountdown();
                }
            } else {
                mGameTimer.setBase(mHasSynchronizedStart ? mSynchronizedStartAt : SystemClock.elapsedRealtime());
                mGameTimer.start();
            }
            announceRoundStart();
            if (mTcpClient != null) mTcpClient.replayPowerups();
            if (mIsServer && mTcpServer != null) mTcpServer.replayPowerups();
        }
        startInactivityVoiceReminder();
        updatePowerupScanButton();
    }

    private void startGameCountdown() {
        startGameCountdown(Globals.getInstance().mTimeLimit * 60L);
    }

    private void startGameCountdown(long timeInSeconds) {
        startGameCountdownMillis(timeInSeconds * 1000);
    }

    private void startGameCountdownMillis(long timeInMillis) {
        if (mGameCountdownTimer != null)
            mGameCountdownTimer.cancel();
        mGameTimerRunning = true;
        mGameCountdownTimer = new CountDownTimer(timeInMillis, 1000) {

            public void onTick(long millisUntilFinished) {
                if (mGameCountdownTimer != this || Globals.getInstance().mGameState == Globals.GAME_STATE_NONE)
                    return;
                String display = ""+String.format(Locale.getDefault(),"%02d:%02d",
                        TimeUnit.MILLISECONDS.toMinutes(millisUntilFinished),
                        TimeUnit.MILLISECONDS.toSeconds(millisUntilFinished) - TimeUnit.MINUTES.toSeconds(
                                TimeUnit.MILLISECONDS.toMinutes(millisUntilFinished)));
                mGameCountDownTV.setText(display);
            }

            public void onFinish() {
                if (mGameCountdownTimer != this || Globals.getInstance().mGameState == Globals.GAME_STATE_NONE)
                    return;
                mGameCountdownTimer = null;
                mGameTimerRunning = false;
                finishTimedGame();
            }
        };
        mGameCountdownTimer.start();
    }

    private void finishTimedGame() {
        Log.d(TAG, "Game time ended!");
        Toast.makeText(getApplicationContext(), getString(R.string.dialog_game_time_expired), Toast.LENGTH_SHORT).show();
        playSound(R.raw.eliminated);
        if (mUseNetwork && !isDedicatedServerConnection())
            // A peer game's timers are local.  Notify the other phones before
            // stopping this listener, otherwise a peer host looks like it was
            // cancelled and its teammates can continue the finished round.
            endUDPGame();
        // The server reply can be delayed or lost. Stop spawning and shooting locally now.
        endGame();
    }

    private int resolveShotMode(int shotMode) {
        Globals globals = Globals.getInstance();
        if (hasPowerup(Powerups.FULL_AUTO) || hasPowerup(Powerups.FULL_AUTO_90))
            return Globals.SHOT_MODE_FULL_AUTO;
        if (Globals.getInstance().mTournamentMode && !isLocalBoss())
            return Globals.SHOT_MODE_SINGLE;
        switch (shotMode) {
            case Globals.SHOT_MODE_SINGLE:
                if (globals.mAllowSingleShotMode) return Globals.SHOT_MODE_SINGLE;
                if (globals.mAllowBurst3ShotMode) return Globals.SHOT_MODE_BURST;
                break;
            case Globals.SHOT_MODE_BURST:
                if (globals.mAllowBurst3ShotMode) return Globals.SHOT_MODE_BURST;
                if (globals.mAllowAutoShotMode) return Globals.SHOT_MODE_FULL_AUTO;
                break;
            case Globals.SHOT_MODE_FULL_AUTO:
                if (globals.mAllowAutoShotMode) return Globals.SHOT_MODE_FULL_AUTO;
                break;
        }
        if (globals.mAllowSingleShotMode) return Globals.SHOT_MODE_SINGLE;
        if (globals.mAllowBurst3ShotMode) return Globals.SHOT_MODE_BURST;
        return Globals.SHOT_MODE_FULL_AUTO;
    }

    // Config 00 00 09 xx yy ff c8 ff ff 80 01 34 - xx is the number of shots and if you set yy to 01 for full auto for xx shots or 00 for single shot mode, increasing yy decreases RoF
    // setting 03 03 for shots and RoF gives a good 3 shot burst, 03 01 is so fast that you feel 1 recoil for 3 shots
    private void setShotMode(int shotMode) {
        shotMode = resolveShotMode(shotMode);
        mCurrentShotMode = shotMode;
        int labelResource;
        if (shotMode == Globals.SHOT_MODE_SINGLE)
            labelResource = R.string.shot_mode_single;
        else if (shotMode == Globals.SHOT_MODE_BURST)
            labelResource = R.string.shot_mode_burst3;
        else
            labelResource = R.string.shot_mode_auto;
        mShotModeTV.setText(labelResource);
        if (mBossShotModeTV != null)
            mBossShotModeTV.setText(labelResource);
        if (mPowerupSavedShotMode < 0) {
            SharedPreferences.Editor editor = sharedPreferences.edit();
            editor.putInt(PREF_SHOT_MODE, mCurrentShotMode);
            editor.apply();
        }
        // Keep the permitted selection even while disconnected so reconnects cannot restore a banned mode.
        byte[] config = new byte[20];
        config[0]  = WEAPON_PROFILE;
        config[2]  = (byte)0x09;
        config[7]  = (byte)0xFF;
        config[8]  = (byte)0xFF;
        config[9]  = (byte)0x80; // Recoil strength
        config[10] = (byte)0x02;
        config[11] = (byte)0x34;
        if (shotMode == Globals.SHOT_MODE_SINGLE) {
            config[3] = (byte)0xFE;
            config[4] = (byte)0x00;
        } else if (shotMode == Globals.SHOT_MODE_BURST) {
            config[3] = (byte)0x03;
            config[4] = (byte)0x03;
            if (mBlasterType == BLASTER_TYPE_RIFLE)
                config[9] = (byte)0x78; // Reduce recoil strength on the rifle to make 3 shot mode recoil the correct number of times
        } else if (shotMode == Globals.SHOT_MODE_FULL_AUTO) {
            config[3] = (byte)0xFE;
            config[4] = (byte)0x01;
        }
        int firingMode = resolveFiringMode();
        switch (firingMode) {
            case Globals.FIRING_MODE_OUTDOOR_NO_CONE:
                config[5]  = (byte)0xFF;
                config[6]  = (byte)0x00;
                break;
            case Globals.FIRING_MODE_OUTDOOR_WITH_CONE:
                config[5]  = (byte)0xFF;
                config[6]  = (byte)0xC8;
                break;
            case Globals.FIRING_MODE_INDOOR_NO_CONE:
                config[5]  = (byte)0x19;
                config[6]  = (byte)0x00;
        }
        if (mConfigCharacteristic != null && mBluetoothLeService != null) {
            mConfigCharacteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            mBluetoothLeService.writeCharacteristic(mConfigCharacteristic, config);
        }
        if (isLocalBoss() && mSecondaryConfigCharacteristic != null
                && mSecondaryBluetoothLeService != null) {
            byte[] secondaryConfig = config.clone();
            if (shotMode == Globals.SHOT_MODE_BURST)
                secondaryConfig[9] = mSecondaryBlasterType == BLASTER_TYPE_RIFLE
                        ? (byte) 0x78 : (byte) 0x80;
            mSecondaryConfigCharacteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
            mSecondaryBluetoothLeService.writeCharacteristic(mSecondaryConfigCharacteristic,
                    secondaryConfig);
        }
    }

    // Config 10 00 02 02 ff and 15 sets of 00 disables recoil
    // Config 10 00 02 03 ff and 15 sets of 00 enables recoil
    private void setRecoil(boolean enabled) {
        // Tournament enforces the requested setting, but battery protection takes
        // precedence for each gun. Never save a low-power override as a user preference.
        if (Globals.getInstance().mTournamentMode)
            enabled = true;
        mRecoilEnabled = enabled;
        updateRecoilDisplay();
        if (sharedPreferences != null) {
            SharedPreferences.Editor editor = sharedPreferences.edit();
            editor.putBoolean(PREF_RECOIL_ENABLED, mRecoilEnabled);
            editor.apply();
        }
        applyGunRecoil(false);
        if (isLocalBoss()) applyGunRecoil(true);
    }

    private GunPowerMode gunPowerMode(boolean secondary) {
        int slot = secondary ? 1 : 0;
        String address = secondary ? mSecondaryDeviceAddress : mDeviceAddress;
        if (address == null) address = "";
        if (!address.equals(mGunPowerAddresses[slot])) {
            mGunPowerAddresses[slot] = address;
            String normalized = normalizeBluetoothAddress(address);
            String key = normalized.isEmpty() ? null : PREF_GUN_LOW_POWER_PREFIX + normalized;
            mGunPowerPreferenceKeys[slot] = key;
            mGunPowerModes[slot].reset(key != null && sharedPreferences != null
                    && readBooleanPreference(sharedPreferences, key, false));
            mLowPowerWriteAttempts[slot] = 0;
        }
        return mGunPowerModes[slot];
    }

    private boolean updateGunPowerMode(boolean secondary) {
        GunBattery battery = secondary ? mSecondGunBattery : mGunBattery;
        GunPowerMode power = gunPowerMode(secondary);
        boolean before = power.isLowPower();
        // A remembered pistol latch is safe while its identity is being read,
        // but must never apply pistol voltage thresholds to a known rifle.
        if (battery.isUncalibratedType()) power.reset(false);
        else power.updateVoltage(battery.voltageMillivolts());
        if (power.isLowPower() == before) return false;
        String key = mGunPowerPreferenceKeys[secondary ? 1 : 0];
        if (key != null && sharedPreferences != null) {
            SharedPreferences.Editor editor = sharedPreferences.edit();
            if (power.isLowPower()) editor.putBoolean(key, true);
            else editor.remove(key);
            editor.apply();
        }
        applyGunRecoil(secondary);
        Log.i("GunBattery", "Low power " + (power.isLowPower() ? "enabled" : "cleared")
                + " slot=" + (secondary ? 1 : 0));
        return true;
    }

    private void applyGunRecoil(boolean secondary) {
        // Resolve the address before setting the retry budget (changing guns resets it).
        gunPowerMode(secondary);
        mLowPowerWriteAttempts[secondary ? 1 : 0] = 0;
        writeGunRecoil(secondary);
    }

    private void writeGunRecoil(boolean secondary) {
        if (secondary && !isLocalBoss()) return;
        BluetoothLeService service = secondary ? mSecondaryBluetoothLeService : mBluetoothLeService;
        BluetoothGattCharacteristic characteristic = secondary
                ? mSecondaryConfigCharacteristic : mConfigCharacteristic;
        if (service == null || characteristic == null) return;
        GunPowerMode power = gunPowerMode(secondary);
        if (power.isLowPower()) mLowPowerWriteAttempts[secondary ? 1 : 0]++;
        characteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        service.writeCharacteristic(characteristic,
                power.recoilCommand(mRecoilEnabled, Globals.getInstance().mTournamentMode));
    }

    private void handleLowPowerWriteFinished(Intent intent, boolean secondary) {
        int slot = secondary ? 1 : 0;
        if (!(secondary ? mSecondaryCommunicating : mCommunicating)
                || !GattAttributes.RECOIL_CONFIG_UUID.equals(
                intent.getStringExtra(BluetoothLeService.EXTRA_UUID))
                || intent.getIntExtra(BluetoothLeService.EXTRA_STATUS, BluetoothGatt.GATT_FAILURE)
                == BluetoothGatt.GATT_SUCCESS || !gunPowerMode(secondary).isLowPower()
                || mLowPowerWriteAttempts[slot] == 0
                || mLowPowerWriteAttempts[slot] >= MAX_LOW_POWER_WRITE_ATTEMPTS) return;
        if (Arrays.equals(intent.getByteArrayExtra(BluetoothLeService.EXTRA_DATA),
                gunPowerMode(secondary).recoilCommand(mRecoilEnabled, Globals.getInstance().mTournamentMode)))
            writeGunRecoil(secondary);
    }

    private void updateRecoilDisplay() {
        boolean lowPower = gunPowerMode(false).isLowPower();
        if (mRecoilLabelTV != null)
            mRecoilLabelTV.setText(lowPower ? R.string.gun_low_power : R.string.recoil_label);
        if (mRecoilModeTV != null)
            mRecoilModeTV.setText(gunPowerMode(false).recoilEnabled(mRecoilEnabled,
                    Globals.getInstance().mTournamentMode) ? R.string.recoil_enabled : R.string.recoil_disabled);
        View first = findViewById(R.id.boss_primary_power_tv);
        if (first != null) first.setVisibility(mCommunicating && lowPower ? View.VISIBLE : View.GONE);
        View second = findViewById(R.id.boss_secondary_power_tv);
        if (second != null) second.setVisibility(mSecondaryCommunicating
                && gunPowerMode(true).isLowPower() ? View.VISIBLE : View.GONE);
    }

    @Override
    protected void onResume() {
        super.onResume();
        AdbUpdateReceiver.bind(this);
        syncEventControls();
        mActivityResumed = true;
        if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
            enableGameLock();
        updateGpsCoordinatesDisplay();
        checkLocationSettingsOnLaunch();
        if (mUseHubAutoJoin && mRecoilWifiAutoJoiner != null)
            mRecoilWifiAutoJoiner.start();
        if (!mGattReceiverRegistered) {
            ContextCompat.registerReceiver(this, mGattUpdateReceiver, makeGattUpdateIntentFilter(), ContextCompat.RECEIVER_NOT_EXPORTED);
            mGattReceiverRegistered = true;
        }
        if (!mConnected && !mCommunicating && mBluetoothLeService != null
                && mDeviceAddress != null && !mDeviceAddress.isEmpty()) {
            if (mPrimaryReconnectActive)
                mLastPrimaryConnectAttemptAt = SystemClock.elapsedRealtime();
            final boolean result = mBluetoothLeService.connect(mDeviceAddress);
            Log.d(TAG, "Connect request result=" + result);
            if (!result)
                handleDisconnect();
        }
        if (mPrimaryReconnectActive)
            schedulePrimaryReconnect();
        else
            startSavedGunReconnectOnLaunch();
        if (isLocalBoss() && !mSecondaryDeviceAddress.isEmpty()) {
            if (!mSecondaryConnected && !mSecondaryCommunicating && mSecondaryBluetoothLeService != null)
                mSecondaryBluetoothLeService.connect(mSecondaryDeviceAddress);
            else if (mSecondaryBluetoothLeService == null)
                setupSecondaryBLEServiceConnection();
            scheduleSecondaryReconnect();
        }
        if (!mBluetoothReceiverRegistered) {
            IntentFilter filter = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
            registerReceiver(mBluetoothReceiver, filter);
            mBluetoothReceiverRegistered = true;
        }
        if (!mNetworkReceiverRegistered) {
            ContextCompat.registerReceiver(this, mUDPUpdateReceiver, makeUDPUpdateIntentFilter(), ContextCompat.RECEIVER_NOT_EXPORTED);
            mNetworkReceiverRegistered = true;
        }
        if (mTcpClient != null) mTcpClient.replayPowerups();
        if (mIsServer && mTcpServer != null) mTcpServer.replayPowerups();
        setupUDPServiceConnection();
        setupTcpClientServiceConnection();
        setupTcpServerServiceConnection();
        startPeerUdpServerIfTcpReady();
        consumePendingServerEvent();
        restoreMissedGattSetup();
        recoverCompletedReloadWrites();
        if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE && mPrimaryReconnectActive
                && !mCommunicating && !(isLocalBoss() && mSecondaryCommunicating))
            showWeaponDisconnect();
        if (mUseNetwork && Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) {
            if (!isDedicatedServerConnection() && mUDPListenerService != null)
                mIsServer = mUDPListenerService.isPeerStateAuthority();
            showEndGameVoteRequest();
        }
        startGameInviteListening();
        // The TCP service can receive a lobby snapshot while this activity is paused.  Reapply
        // device-side tournament rules before the player can use a reconnected blaster.
        updatePlayerSettings();
        if (mRespawnQrOpenWhenResumed) {
            mRespawnQrOpenWhenResumed = false;
            openRespawnQrScanner();
        } else if (mTeamAssignmentQrOpenWhenResumed) {
            mTeamAssignmentQrOpenWhenResumed = false;
            openTeamAssignmentQrScanner();
        } else if (mCtfQrOpenWhenResumed) {
            mCtfQrOpenWhenResumed = false;
            openCtfQrScanner();
        } else {
            resumeQrScanner();
        }
        updatePowerupScanButton();
        if (mPowerupQrOpenWhenResumed) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M
                    || ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                    == PackageManager.PERMISSION_GRANTED)
                openPowerupQrScanner();
        } else {
            resumePowerupQrScanner();
        }
        startRespawnQrVoiceReminder();
        if (Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING
                && !mStartGameTimer)
            startInactivityVoiceReminder();
        mLobbyHandler.removeCallbacks(mLobbyPulse);
        mLobbyHandler.post(mLobbyPulse);
        if (mAppUpdates != null) mAppUpdates.onResume();
    }

    /** Service discovery can also complete while the activity receiver is paused. */
    private void restoreMissedGattSetup() {
        if (mBluetoothLeService != null && mBluetoothLeService.isConnected()
                && mTelemetryCharacteristic == null) {
            mGattUpdateReceiver.onReceive(this, new Intent(BluetoothLeService.ACTION_GATT_CONNECTED));
            mGattUpdateReceiver.onReceive(this, new Intent(BluetoothLeService.ACTION_GATT_SERVICES_DISCOVERED));
        }
        if (isLocalBoss() && mSecondaryBluetoothLeService != null
                && mSecondaryBluetoothLeService.isConnected()
                && mSecondaryTelemetryCharacteristic == null) {
            mGattUpdateReceiver.onReceive(this, new Intent(BluetoothLeService.ACTION_GATT_CONNECTED)
                    .putExtra(BluetoothLeService.EXTRA_WEAPON_SLOT, 1));
            mGattUpdateReceiver.onReceive(this, new Intent(BluetoothLeService.ACTION_GATT_SERVICES_DISCOVERED)
                    .putExtra(BluetoothLeService.EXTRA_WEAPON_SLOT, 1));
        }
    }

    /** A reload can finish in the service while this activity's receiver is paused. */
    private void recoverCompletedReloadWrites() {
        // Network broadcasts are asynchronous. Do not replay a refill ahead of
        // an EMP retained by the service while this receiver was paused.
        if (hasPendingEmpReplay())
            return;
        if (mBluetoothLeService != null && mCommandCharacteristic != null
                && mPendingReloadCommand != null) {
            Intent completed = mBluetoothLeService.getCompletedWriteResult(
                    mCommandCharacteristic, mPendingReloadCommand);
            if (completed != null)
                mGattUpdateReceiver.onReceive(this, completed);
        }
        if (isLocalBoss() && mSecondaryBluetoothLeService != null
                && mSecondaryCommandCharacteristic != null
                && mSecondaryPendingReloadCommand != null) {
            Intent completed = mSecondaryBluetoothLeService.getCompletedWriteResult(
                    mSecondaryCommandCharacteristic, mSecondaryPendingReloadCommand);
            if (completed != null)
                mGattUpdateReceiver.onReceive(this, completed);
        }
        finishUnblockedReloads();
    }

    private boolean hasPendingEmpReplay() {
        if (!mUseNetwork || Globals.getInstance().mPowerupQrRequired == 0
                || mActivePeerRoundToken == null)
            return false;
        JSONObject state = mIsServer && mTcpServer != null ? mTcpServer.powerupAuthoritySnapshot()
                : mTcpClient == null ? null : mTcpClient.powerupAuthoritySnapshot();
        if (state == null || !mActivePeerRoundToken.equals(state.optString(TcpServer.JSON_ROUND_TOKEN)))
            return false;
        try {
            Powerups.Snapshot snapshot = TcpServer.readPowerupSnapshot(state);
            int player = Globals.getInstance().mPlayerID & 255;
            int life = currentDeathCount();
            long now = SystemClock.elapsedRealtime();
            for (Powerups.Grant grant : snapshot.grants) {
                if (grant.kind != Powerups.EMP || grant.expiresAt <= now)
                    continue;
                for (int i = 0; i < grant.targets.length; i++)
                    if (grant.targets[i] == player && grant.targetLives[i] == life)
                        return true;
            }
        } catch (JSONException | IllegalArgumentException e) {
            Log.w(TAG, "Cannot recover a reload ahead of an invalid retained power-up state", e);
            return true;
        }
        return false;
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (hasWindowFocus) syncEventControls();
        // A system dialog or an accidental swipe can make the bars visible.
        // Reassert sticky mode as soon as this active game regains focus.
        if (hasWindowFocus && Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
            enableGameLock();
    }

    @Override
    protected void onPause() {
        mActivityResumed = false;
        if (mAppUpdates != null) mAppUpdates.onPause();
        mPlayerDataRequestedUntil = 0;
        if (mPowerupRevealCurrent != 0) {
            speakRoundVoicePrompt(PowerupPresentation.voice(mPowerupRevealCurrent));
            mPowerupRevealCurrent = 0;
        }
        while (!mPowerupRevealQueue.isEmpty())
            speakRoundVoicePrompt(PowerupPresentation.voice(mPowerupRevealQueue.removeFirst()));
        if (mPowerupRoulette != null) mPowerupRoulette.cancel();
        if (!keepGunSessionRunning()) clearPrimaryReconnectCallback();
        if (!keepGunSessionRunning() && mSecondaryReconnectRunnable != null) {
            mWeaponPairingHandler.removeCallbacks(mSecondaryReconnectRunnable);
            mSecondaryReconnectRunnable = null;
        }
        dismissGameControlDialog();
        dismissStopHostingDialog();
        if (!keepGunSessionRunning()) mLobbyHandler.removeCallbacks(mLobbyPulse);
        if (mScanningSecondary)
            stopBLEScan();
        if (mGameInviteDialog != null)
            dismissGameInvite(mGameInviteDialog, mPendingGameInviteID, true);
        cancelNetworkOptionsWifiWait();
        // Trigger identification relies on receiver-delivered BLE telemetry.
        // Do not leave a half-finished probe alive while the activity is in
        // the background, where it could later be mistaken for a real gun.
        if (mCollectingNewWeaponCandidates || mTriggerPairingActive
                || mWeaponPairingDialog != null) {
            cancelNewWeaponPairing();
            returnFromNewWeaponPairing();
        }
        if (mRecoilWifiAutoJoiner != null)
            mRecoilWifiAutoJoiner.stop();
        stopRespawnQrVoiceReminder();
        stopInactivityVoiceReminder();
        if (isQrScannerActive() && mRespawnQrScanner != null) {
            try {
                mRespawnQrScanner.pause();
            } catch (RuntimeException e) {
                Log.w(TAG, "Unable to pause QR scanner", e);
            }
        }
        if (mPowerupQrScannerActive && mPowerupQrScanner != null) {
            try {
                mPowerupQrScanner.pause();
            } catch (RuntimeException e) {
                Log.w(TAG, "Unable to pause power-up QR scanner", e);
            }
        }
        // Telemetry drives the five-second health check and gameplay. Focus
        // loss must not stop receiving it while that health check keeps running.
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        AdbUpdateReceiver.unbind(this);
        if (mAppUpdates != null) mAppUpdates.close();
        if (isFinishing()) stopService(new Intent(this, GameRelayService.class));
        if (mGattReceiverRegistered) {
            mGattReceiverRegistered = false;
            unregisterReceiver(mGattUpdateReceiver);
        }
        if (mBluetoothReceiverRegistered) {
            mBluetoothReceiverRegistered = false;
            unregisterReceiver(mBluetoothReceiver);
        }
        if (mNetworkReceiverRegistered) {
            mNetworkReceiverRegistered = false;
            unregisterReceiver(mUDPUpdateReceiver);
        }
        mPowerupHandler.removeCallbacksAndMessages(null);
        if (mPowerupRoulette != null) mPowerupRoulette.cancel();
        cancelPrimaryReconnect();
        clearGrenadePairingSignal();
        clearPendingGrenadePairing();
        BluetoothLeService.setFireTimingCapture(false);
        dismissGameControlDialog();
        dismissStopHostingDialog();
        mLobbyHandler.removeCallbacksAndMessages(null);
        if (mStartWizardDialog != null) {
            mStartWizardDialog.dismiss();
            mStartWizardDialog = null;
        }
        if (mGameInviteDialog != null)
            dismissGameInvite(mGameInviteDialog, mPendingGameInviteID, true);
        cancelNetworkOptionsWifiWait();
        cancelNewWeaponPairing();
        clearCombatFeedback();
        resetTeamRespawnQrState();
        stopFlagSiren();
        hidePowerupQrScanner();
        hideWeaponDisconnect();
        stopBLEScan();
        if (mSpawnTimer != null) {
            mSpawnTimer.cancel();
            mSpawnTimer = null;
        }
        if (mReloadTimer != null) {
            mReloadTimer.cancel();
            mReloadTimer = null;
        }
        if (mGameCountdownTimer != null) {
            mGameCountdownTimer.cancel();
            mGameCountdownTimer = null;
        }
        stopConnectFailTest();
        cancelShieldRegeneration();
        cancelHealthRegeneration();
        cancelRespawnShieldBoost();
        resetSecondaryBluetoothServices();
        resetBluetoothServices();
        unbindUDPService();
        unbindTcpClientService();
        unbindTcpServerService();
        if (isFinishing())
            stopNetworkServices();
        shutdownCountdownSpeech();
        if (mLocationSettingsDialog != null) mLocationSettingsDialog.dismiss();
        releaseSoundPool();
        super.onDestroy();
    }

    private void loadFragment() {
        if (mMapFragment == null) return;
        mMapFragment = getSupportFragmentManager().findFragmentById(R.id.map_fragment);
        if (mMapFragment != null)
            return;
        FragmentTransaction mFragmentTransc = mFragmentMgr.beginTransaction();
        RelativeLayout parentLayout = findViewById(R.id.play_layout);
        mFragmentTransc.add(parentLayout.getId(), mMapFragment);
        //mFragmentTransc.addToBackStack(null);
        mFragmentTransc.commit();
    }

    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        return AdbUpdateReceiver.held() || super.dispatchTouchEvent(event);
    }

    @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        return AdbUpdateReceiver.held() || super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed()
    {
        if (AdbUpdateReceiver.held()) return;
        // Back cannot bypass respawn, but a player may confirm leaving the round.
        if (mRespawnQrScannerActive && isTeamQrRespawnActive()) {
            confirmQuitGame();
            return;
        }
        if (isQrScannerActive()) {
            hideQrScanner();
            return;
        }
        if (mPowerupQrScannerActive) {
            hidePowerupQrScanner();
            return;
        }
        Fragment f = getSupportFragmentManager().findFragmentById(R.id.map_fragment);
        if (f != null && mFragmentMgr.getBackStackEntryCount() > 0) {
            mFragmentMgr.popBackStack();
            return;
        }
        if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) {
            confirmQuitGame();
            return;
        }
        if (eventControlsRestricted()) {mEventKiosk.showOrganizerUnlock();return;}
        super.onBackPressed();
    }

    private void removeFragment() {
        Fragment mapFragment = getSupportFragmentManager().findFragmentById(R.id.map_fragment);
        if (mapFragment == null) return;
        FragmentTransaction fragmentTransaction = mFragmentMgr.beginTransaction();
        fragmentTransaction.remove(mapFragment);
        fragmentTransaction.commit();
    }

    private void beginNewWeaponDiscovery() {
        mPreviousWeaponAddress = sharedPreferences == null ? ""
                : normalizeBluetoothAddress(readStringPreference(sharedPreferences,
                PREF_DEVICE_ADDRESS, ""));
        mCollectingNewWeaponCandidates = true;
        mNewWeaponCandidates.clear();
        scheduleNewWeaponDiscoveryFinish();
    }

    @SuppressLint("MissingPermission") // Permissions are checked before starting the scan.
    private void beginSecondGunScan() {
        if (!isLocalBoss() || !mCommunicating
                || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE || mScanning)
            return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
                != PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED)) {
            mSecondaryScanPendingPermission = true;
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT}, REQUEST_CODE_BLUETOOTH_PERMISSIONS);
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            mSecondaryScanPendingPermission = true;
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION},
                    REQUEST_CODE_LOCATION_PERMISSIONS);
            return;
        }
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            Toast.makeText(this, R.string.second_gun_scan_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        mBluetoothLeScanner = adapter.getBluetoothLeScanner();
        if (mBluetoothLeScanner == null) {
            Toast.makeText(this, R.string.second_gun_scan_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        mSecondaryWeaponCandidates.clear();
        mLeScanCallback = createLEScanCallback();
        mScanning = true;
        mScanningSecondary = true;
        try {
            mBluetoothLeScanner.startScan(mLeScanCallback);
        } catch (SecurityException | IllegalStateException e) {
            Log.w(TAG, "Unable to scan for second boss gun", e);
            stopBLEScan();
            Toast.makeText(this, R.string.second_gun_scan_failed, Toast.LENGTH_SHORT).show();
            return;
        }
        mSecondaryScanFinish = () -> {
            mSecondaryScanFinish = null;
            finishSecondGunScan();
        };
        mWeaponPairingHandler.postDelayed(mSecondaryScanFinish,
                NEW_WEAPON_DISCOVERY_WINDOW_MS);
        updateSecondGunControls();
    }

    private void finishSecondGunScan() {
        if (!mScanningSecondary)
            return;
        stopBLEScan();
        if (mSecondaryWeaponCandidates.isEmpty()) {
            Toast.makeText(this, R.string.second_gun_scan_empty, Toast.LENGTH_LONG).show();
            return;
        }
        String[] labels = new String[mSecondaryWeaponCandidates.size()];
        for (int index = 0; index < labels.length; index++) {
            WeaponCandidate candidate = mSecondaryWeaponCandidates.get(index);
            labels[index] = candidate.name + " (" + candidate.address + ")";
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.second_gun_scan_title)
                .setItems(labels, (dialog, which) -> {
                    if (which >= 0 && which < mSecondaryWeaponCandidates.size())
                        selectSecondGun(mSecondaryWeaponCandidates.get(which).address);
                    mSecondaryWeaponCandidates.clear();
                })
                .setNegativeButton(android.R.string.cancel, (dialog, which) ->
                        mSecondaryWeaponCandidates.clear())
                .show();
    }

    private void selectSecondGun(String address) {
        String normalized = normalizeBluetoothAddress(address);
        if (normalized.isEmpty() || normalized.equals(mDeviceAddress)) {
            Toast.makeText(this, R.string.second_gun_same_as_primary,
                    Toast.LENGTH_SHORT).show();
            return;
        }
        resetSecondaryBluetoothServices();
        mSecondaryDeviceAddress = normalized;
        sharedPreferences.edit().putString(PREF_SECONDARY_DEVICE_ADDRESS, normalized).apply();
        setupSecondaryBLEServiceConnection();
        updateSecondGunControls();
    }

    private void scheduleNewWeaponDiscoveryFinish() {
        if (mNewWeaponDiscoveryRunnable != null)
            mWeaponPairingHandler.removeCallbacks(mNewWeaponDiscoveryRunnable);
        mNewWeaponDiscoveryRunnable = () -> {
            mNewWeaponDiscoveryRunnable = null;
            finishNewWeaponDiscovery();
        };
        mWeaponPairingHandler.postDelayed(mNewWeaponDiscoveryRunnable, NEW_WEAPON_DISCOVERY_WINDOW_MS);
    }

    private void finishNewWeaponDiscovery() {
        if (!mCollectingNewWeaponCandidates || isFinishing() || isDestroyed())
            return;
        if (mNewWeaponCandidates.isEmpty()) {
            // Keep looking until the existing connection timeout. BLE scan
            // callbacks can be delayed for a recently powered-on blaster.
            scheduleNewWeaponDiscoveryFinish();
            return;
        }
        mCollectingNewWeaponCandidates = false;
        stopBLEScan();
        // A player needs time to read the chooser and hold a trigger. The
        // scan timeout is only for finding a first viable blaster; each probe
        // has its own timeout below.
        stopConnectFailTest();
        if (mNewWeaponCandidates.size() == 1) {
            connectToWeaponCandidate(mNewWeaponCandidates.get(0));
        } else {
            showMultipleWeaponPairingDialog();
        }
    }

    private void addNewWeaponCandidate(String address, String name) {
        if (!mCollectingNewWeaponCandidates || address == null)
            return;
        for (WeaponCandidate candidate : mNewWeaponCandidates) {
            if (address.equals(candidate.address))
                return;
        }
        mNewWeaponCandidates.add(new WeaponCandidate(address, name));
    }

    private void showMultipleWeaponPairingDialog() {
        if (isFinishing() || isDestroyed() || mNewWeaponCandidates.size() < 2)
            return;
        if (mWeaponPairingDialog != null)
            mWeaponPairingDialog.dismiss();
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.weapon_pairing_title)
                .setMessage(getString(R.string.weapon_pairing_message, mNewWeaponCandidates.size()))
                .setNegativeButton(android.R.string.cancel,
                        (ignored, which) -> abandonNewWeaponPairing())
                .create();
        mWeaponPairingDialog = dialog;
        dialog.setOnDismissListener(ignored -> {
            if (mWeaponPairingDialog == dialog)
                mWeaponPairingDialog = null;
        });
        dialog.setOnCancelListener(ignored -> abandonNewWeaponPairing());
        dialog.show();
        beginTriggerWeaponPairing();
    }

    private void beginTriggerWeaponPairing() {
        if (mNewWeaponCandidates.size() < 2)
            return;
        mTriggerPairingActive = true;
        mTriggerProbeIndex = -1;
        mTriggerProbeAddress = null;
        probeNextWeaponTrigger();
    }

    private void probeNextWeaponTrigger() {
        if (!mTriggerPairingActive)
            return;
        cancelTriggerProbeCallbacks();
        // Closing first makes each GATT service/discovery cycle belong to only
        // one candidate. BluetoothLeService invalidates late callbacks on close.
        resetBluetoothServices();
        mTriggerProbeIndex++;
        if (mTriggerProbeIndex >= mNewWeaponCandidates.size()) {
            // Keep listening until the player either holds a trigger during
            // that gun's probe window or chooses Cancel. This avoids making
            // them start the entire discovery flow again just because the
            // trigger was held a moment too late.
            mTriggerProbeIndex = -1;
            mTriggerProbeAddress = null;
            mTriggerProbeRetryRunnable = () -> {
                mTriggerProbeRetryRunnable = null;
                if (mTriggerPairingActive)
                    probeNextWeaponTrigger();
            };
            mWeaponPairingHandler.postDelayed(mTriggerProbeRetryRunnable,
                    NEW_WEAPON_TRIGGER_RETRY_DELAY_MS);
            return;
        }
        WeaponCandidate candidate = mNewWeaponCandidates.get(mTriggerProbeIndex);
        mTriggerProbeAddress = candidate.address;
        mDeviceAddress = candidate.address;
        TextView connectStatusTV = findViewById(R.id.connect_status_tv);
        if (connectStatusTV != null)
            connectStatusTV.setText(getString(R.string.weapon_pairing_checking, candidate.name));
        final String candidateAddress = candidate.address;
        mTriggerProbeConnectRunnable = () -> {
            mTriggerProbeConnectRunnable = null;
            if (!mTriggerPairingActive || !candidateAddress.equals(mTriggerProbeAddress))
                return;
            setupBLEServiceConnection();
            mTriggerProbeTimeoutRunnable = () -> {
                if (mTriggerPairingActive && candidateAddress.equals(mTriggerProbeAddress))
                    probeNextWeaponTrigger();
            };
            mWeaponPairingHandler.postDelayed(mTriggerProbeTimeoutRunnable,
                    NEW_WEAPON_TRIGGER_PROBE_TIMEOUT_MS);
        };
        mWeaponPairingHandler.postDelayed(mTriggerProbeConnectRunnable, 250L);
    }

    private void cancelTriggerProbeCallbacks() {
        if (mTriggerProbeConnectRunnable != null) {
            mWeaponPairingHandler.removeCallbacks(mTriggerProbeConnectRunnable);
            mTriggerProbeConnectRunnable = null;
        }
        if (mTriggerProbeRetryRunnable != null) {
            mWeaponPairingHandler.removeCallbacks(mTriggerProbeRetryRunnable);
            mTriggerProbeRetryRunnable = null;
        }
        cancelTriggerProbeTimeout();
    }

    private void cancelTriggerProbeTimeout() {
        if (mTriggerProbeTimeoutRunnable != null) {
            mWeaponPairingHandler.removeCallbacks(mTriggerProbeTimeoutRunnable);
            mTriggerProbeTimeoutRunnable = null;
        }
    }

    private void scheduleWeaponSyncTriggerHint() {
        cancelWeaponSyncTriggerHint();
        if (mTriggerPairingActive)
            return;
        mWeaponSyncTriggerHintRunnable = new Runnable() {
            @Override public void run() {
                if (mWeaponSyncTriggerHintRunnable != this)
                    return;
                mWeaponSyncTriggerHintRunnable = null;
                if (!mConnected || mCommunicating || mTriggerPairingActive
                        || isFinishing() || isDestroyed())
                    return;
                mWeaponSyncTriggerHintShown = true;
                TextView status = findViewById(R.id.connect_status_tv);
                if (status != null)
                    status.setText(R.string.connect_status_hold_trigger);
                Toast.makeText(getApplicationContext(), R.string.connect_status_hold_trigger,
                        Toast.LENGTH_LONG).show();
            }
        };
        mWeaponPairingHandler.postDelayed(mWeaponSyncTriggerHintRunnable,
                WEAPON_SYNC_TRIGGER_HINT_DELAY_MS);
    }

    private void cancelWeaponSyncTriggerHint() {
        if (mWeaponSyncTriggerHintRunnable != null) {
            mWeaponPairingHandler.removeCallbacks(mWeaponSyncTriggerHintRunnable);
            mWeaponSyncTriggerHintRunnable = null;
        }
        mWeaponSyncTriggerHintShown = false;
    }

    private void connectToWeaponCandidate(WeaponCandidate candidate) {
        if (candidate == null)
            return;
        mDeviceAddress = candidate.address;
        TextView connectStatusTV = findViewById(R.id.connect_status_tv);
        if (connectStatusTV != null)
            connectStatusTV.setText(R.string.connect_status_connecting);
        setupBLEServiceConnection();
        // Discovery deliberately pauses for three seconds before a lone
        // candidate is selected, so give its actual GATT connection a full
        // connection window instead of counting that discovery time against it.
        startConnectFailTest();
    }

    private void completeTriggerWeaponPairing(byte[] telemetry) {
        if (!mTriggerPairingActive)
            return;
        mTriggerPairingActive = false;
        mTriggerProbeAddress = null;
        cancelTriggerProbeCallbacks();
        mNewWeaponCandidates.clear();
        mPreviousWeaponAddress = "";
        if (mWeaponPairingDialog != null) {
            AlertDialog dialog = mWeaponPairingDialog;
            mWeaponPairingDialog = null;
            dialog.dismiss();
        }
        if (sharedPreferences != null)
            sharedPreferences.edit().putString(PREF_DEVICE_ADDRESS, mDeviceAddress).apply();
        Toast.makeText(getApplicationContext(), R.string.weapon_pairing_selected, Toast.LENGTH_SHORT).show();
        if (mBluetoothLeService != null && mIdCharacteristic != null)
            mBluetoothLeService.readCharacteristic(mIdCharacteristic);
        playSound(R.raw.spawn);
        // Reprocess this packet with the normal game path so the connected
        // weapon immediately receives its settings and the play screen opens.
        processTelemetryData(telemetry);
    }

    private void cancelNewWeaponPairing() {
        boolean pairingWasActive = mCollectingNewWeaponCandidates || mTriggerPairingActive
                || mWeaponPairingDialog != null || !mNewWeaponCandidates.isEmpty();
        mCollectingNewWeaponCandidates = false;
        mTriggerPairingActive = false;
        mTriggerProbeAddress = null;
        mTriggerProbeIndex = -1;
        if (mNewWeaponDiscoveryRunnable != null) {
            mWeaponPairingHandler.removeCallbacks(mNewWeaponDiscoveryRunnable);
            mNewWeaponDiscoveryRunnable = null;
        }
        cancelTriggerProbeCallbacks();
        mNewWeaponCandidates.clear();
        if (mWeaponPairingDialog != null) {
            AlertDialog dialog = mWeaponPairingDialog;
            mWeaponPairingDialog = null;
            dialog.dismiss();
        }
        if (pairingWasActive)
            mDeviceAddress = mPreviousWeaponAddress;
        mPreviousWeaponAddress = "";
    }

    private void abandonNewWeaponPairing() {
        // The dialog may already be in Android's dismissal path. Clear our
        // reference first so cancellation does not try to dismiss it again.
        mWeaponPairingDialog = null;
        cancelNewWeaponPairing();
        returnFromNewWeaponPairing();
    }

    private void returnFromNewWeaponPairing() {
        cancelPrimaryReconnect();
        stopConnectFailTest();
        stopBLEScan();
        resetBluetoothServices();
        if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) {
            handleDisconnect();
            return;
        }
        showConnectLayout();
        if (mConnectButton != null)
            mConnectButton.setEnabled(true);
        if (mReconnectButton != null)
            mReconnectButton.setEnabled(true);
        if (mDedicatedServerButton != null)
            mDedicatedServerButton.setEnabled(true);
        if (mQRConnectButton != null)
            mQRConnectButton.setEnabled(true);
        TextView connectStatusTV = findViewById(R.id.connect_status_tv);
        if (connectStatusTV != null)
            connectStatusTV.setText(R.string.connect_status_not_connected);
    }

    static boolean isTriggerHeld(byte[] telemetry) {
        return telemetry != null && telemetry.length > RECOIL_OFFSET_BUTTONS
                && ((telemetry[RECOIL_OFFSET_BUTTONS] & RECOIL_TRIGGER_BIT) != 0);
    }

    private ScanCallback mLeScanCallback;

    @SuppressLint("MissingPermission") // Permission is checked before scanning begins.
    private ScanCallback createLEScanCallback() {
        return new ScanCallback() {
            private boolean isCurrentScan() {
                return mLeScanCallback == this && mScanning && !isFinishing() && !isDestroyed();
            }

            @Override
            public void onScanResult(int callbackType, ScanResult result) {
                super.onScanResult(callbackType, result);
                if (isCurrentScan() && result != null)
                    checkDeviceName(result.getDevice());
            }

            @Override
            public void onBatchScanResults(List<ScanResult> results) {
                super.onBatchScanResults(results);
                if (!isCurrentScan() || results == null) return;
                for (ScanResult result : results) {
                    if (result != null && checkDeviceName(result.getDevice()))
                        return;
                }
            }

            @Override
            public void onScanFailed(int errorCode) {
                super.onScanFailed(errorCode);
                if (!isCurrentScan()) return;
                Log.w(TAG, "Bluetooth scan failed: " + errorCode);
                if (mScanningSecondary) {
                    stopBLEScan();
                    Toast.makeText(FullscreenActivity.this, R.string.second_gun_scan_failed,
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                stopBLEScan();
                handleDisconnect();
            }

            private boolean checkDeviceName(BluetoothDevice device) {
                if (!isCurrentScan() || device == null) return false;
                final String deviceAddress;
                final String deviceName;
                try {
                    deviceAddress = device.getAddress();
                    deviceName = device.getName();
                } catch (SecurityException e) {
                    Log.w(TAG, "Bluetooth permission was revoked while scanning", e);
                    stopBLEScan();
                    return false;
                }
                if (mScanningSecondary) {
                    if (deviceName != null && deviceName.startsWith("SRG1")
                            && !deviceAddress.equals(mDeviceAddress)) {
                        for (WeaponCandidate candidate : mSecondaryWeaponCandidates) {
                            if (deviceAddress.equals(candidate.address))
                                return false;
                        }
                        mSecondaryWeaponCandidates.add(new WeaponCandidate(deviceAddress,
                                deviceName));
                    }
                    return false;
                }
                boolean hasSavedDevice = mDeviceAddress != null && !mDeviceAddress.isEmpty();
                boolean isMatchingDevice = hasSavedDevice && mDeviceAddress.equals(deviceAddress);
                boolean isAutoDetectedDevice = !hasSavedDevice && deviceName != null && deviceName.startsWith("SRG1");
                if (isAutoDetectedDevice) {
                    addNewWeaponCandidate(deviceAddress, deviceName);
                    return false;
                }
                if (isMatchingDevice) {
                    Log.d(TAG, "Connecting to " + deviceName + " '" + deviceAddress + "'");
                    TextView connectStatusTV = findViewById(R.id.connect_status_tv);
                    if (connectStatusTV != null) {
                        connectStatusTV.setText(R.string.connect_status_connecting);
                    }
                    mDeviceAddress = deviceAddress;
                    stopBLEScan();
                    setupBLEServiceConnection();
                    return true;
                }
                return false;
            }
        };
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_CODE_POWERUP_CAMERA_PERMISSION) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (granted && mPowerupQrOpenWhenResumed && mActivityResumed)
                openPowerupQrScanner();
            else if (!granted) {
                mPowerupQrOpenWhenResumed = false;
                Toast.makeText(this, R.string.error_camera_permission_required,
                        Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (requestCode == REQUEST_CODE_QR_CAMERA_PERMISSION) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            mRespawnQrOpenWhenResumed = granted && isTeamQrRespawnActive();
            mTeamAssignmentQrOpenWhenResumed = granted && isTeamAssignmentScanAvailable();
            mCtfQrOpenWhenResumed = granted && isCtfScanAvailable();
            if (mRespawnQrOpenWhenResumed && mActivityResumed) {
                mRespawnQrOpenWhenResumed = false;
                openRespawnQrScanner();
            } else if (mTeamAssignmentQrOpenWhenResumed && mActivityResumed) {
                mTeamAssignmentQrOpenWhenResumed = false;
                openTeamAssignmentQrScanner();
            } else if (mCtfQrOpenWhenResumed && mActivityResumed) {
                mCtfQrOpenWhenResumed = false;
                openCtfQrScanner();
            } else if (!granted) {
                Toast.makeText(this, R.string.error_camera_permission_required, Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (requestCode != REQUEST_CODE_LOCATION_PERMISSIONS && requestCode != REQUEST_CODE_BLUETOOTH_PERMISSIONS)
            return;

        boolean granted = grantResults.length > 0;
        for (int result : grantResults) {
            granted &= result == PackageManager.PERMISSION_GRANTED;
        }
        if (granted) {
            if (mSecondaryScanPendingPermission) {
                mSecondaryScanPendingPermission = false;
                beginSecondGunScan();
            } else {
                connectWeapon();
            }
        } else {
            mSecondaryScanPendingPermission = false;
            int message = requestCode == REQUEST_CODE_BLUETOOTH_PERMISSIONS
                    ? R.string.error_nearby_devices_permission_required
                    : R.string.error_location_permission_required;
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        }
    }

    private final BroadcastReceiver mBluetoothReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!mBluetoothReceiverRegistered || isFinishing() || isDestroyed() || intent == null)
                return;
            final String action = intent.getAction();
            if (action == null)
                return;

            if (action.equals(BluetoothAdapter.ACTION_STATE_CHANGED)) {
                final int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE,
                        BluetoothAdapter.ERROR);
                if (state == BluetoothAdapter.STATE_ON)
                    connectWeapon();
            }
        }
    };

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        Log.e(TAG, "onActivityResult " + requestCode);
        if (requestCode == REQUEST_QR_SCAN) {

            if (resultCode == RESULT_OK) {
                if (data == null) {
                    Log.w(TAG, "QR scanner returned RESULT_OK without result data");
                    return;
                }
                String scannedAddress = normalizeBluetoothAddress(data.getStringExtra("SCAN_RESULT"));
                if (scannedAddress.isEmpty()) {
                    Log.w(TAG, "QR scanner did not return a valid Bluetooth address");
                    Toast.makeText(getApplicationContext(), R.string.error_invalid_qr_address,
                            Toast.LENGTH_LONG).show();
                    return;
                }
                // Keep the previous selection until a usable address has been validated.
                mDeviceAddress = scannedAddress;
                connectWeapon();
            }
            if(resultCode == RESULT_CANCELED){
                //handle cancel
                Log.e(TAG, "QR cancel");
            }
        } else if (requestCode == REQUEST_ENABLE_BT && resultCode == RESULT_OK) {
            connectWeapon();
        }
    }

    private void connectWeapon() {
        if (isFinishing() || isDestroyed())
            return;
        if (TEST_NETWORK) {
            RelativeLayout connectLayout = findViewById(R.id.connect_layout);
            if (connectLayout != null) connectLayout.setVisibility(View.GONE);
            RelativeLayout playLayout = findViewById(R.id.play_layout);
            if (playLayout != null) playLayout.setVisibility(View.VISIBLE);
            return;
        }

        if (mScanning)
            return;

        // Use this check to determine whether BLE is supported on the device.  Then you can
        // selectively disable BLE-related features.
        if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
            Toast.makeText(this, R.string.ble_not_supported, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            boolean hasScanPermission = checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED;
            boolean hasConnectPermission = checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
            if (!hasScanPermission || !hasConnectPermission) {
                requestPermissions(new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT},
                        REQUEST_CODE_BLUETOOTH_PERMISSIONS);
                return;
            }
        // Location permission is required to scan for Bluetooth LE devices on Android 6 through 11.
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            int hasLocationPermission = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION);
            if (hasLocationPermission != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION},
                        REQUEST_CODE_LOCATION_PERMISSIONS);
                return;
            }
        }

        // Request to turn on Bluetooth if it's not turned on
        BluetoothAdapter bluetoothAdapter = BluetoothAdapter.getDefaultAdapter();
        // Checks if Bluetooth is supported on the device.
        if (bluetoothAdapter == null) {
            Toast.makeText(this, R.string.error_bluetooth_not_supported, Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        if (!bluetoothAdapter.isEnabled()) {
            Log.d(TAG, "Bluetooth is off");
            if (!mActivityResumed) return;
            Intent intentBtEnabled = new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE);
            // The REQUEST_ENABLE_BT constant passed to startActivityForResult() is a locally defined integer (which must be greater than 0), that the system passes back to you in your onActivityResult()
            // implementation as the requestCode parameter.
            startActivityForResult(intentBtEnabled, REQUEST_ENABLE_BT);
            return;
        }

        // Initializes a Bluetooth adapter.  For API level 18 and above, get a reference to
        // BluetoothAdapter through BluetoothManager.
        final BluetoothManager bluetoothManager =
                (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        if (bluetoothManager == null) {
            Log.e(TAG, "Failed to get Bluetooth service");
            return;
        }

        if (mDeviceAddress != null && !mDeviceAddress.isEmpty())
            mLastPrimaryConnectAttemptAt = SystemClock.elapsedRealtime();
        mBluetoothLeScanner = bluetoothAdapter.getBluetoothLeScanner();
        if (mBluetoothLeScanner == null) {
            Log.w(TAG, "Bluetooth scanner unavailable");
            schedulePrimaryReconnect();
            return;
        }
        Log.d(TAG, "starting to scan");
        // Give each scan its own callback identity. Android can deliver callbacks
        // from the old scan after stopScan() or after a new scan has started.
        if (mDeviceAddress == null || mDeviceAddress.isEmpty())
            beginNewWeaponDiscovery();
        else
            cancelNewWeaponPairing();
        mLeScanCallback = createLEScanCallback();
        mScanning = true;
        try {
            mBluetoothLeScanner.startScan(mLeScanCallback);
        } catch (SecurityException | IllegalStateException e) {
            Log.w(TAG, "Unable to start Bluetooth scan", e);
            stopBLEScan();
            schedulePrimaryReconnect();
            return;
        }
        mConnectButton.setEnabled(false);
        mReconnectButton.setEnabled(false);
        mDedicatedServerButton.setEnabled(false);
        mQRConnectButton.setEnabled(false);
        TextView connectStatusTV = findViewById(R.id.connect_status_tv);
        if (connectStatusTV != null) {
            connectStatusTV.setText(R.string.connect_status_scanning);
        }
        startConnectFailTest();
    }

    @SuppressLint("MissingPermission") // Permission is checked before scanning begins.
    private void startConnectFailTest() {
        // Auto disconnect and quit searching if we fail to find a blaster
        mConnected = false;
        if (mConnectFailTimer != null)
            mConnectFailTimer.cancel();
        long timeout = mDeviceAddress != null && !mDeviceAddress.isEmpty()
                && !mTriggerPairingActive && !mCollectingNewWeaponCandidates
                ? GUN_RECONNECT_INTERVAL_MS : CONNECTION_FAIL_TEST_INTERVAL_MILLISECONDS;
        mConnectFailTimer = new CountDownTimer(timeout, timeout) {

            public void onTick(long millisUntilFinished) {
                // Do nothing
            }

            public void onFinish() {
                if (mConnectFailTimer != this)
                    return;
                mConnectFailTimer = null;
                if (!mConnected) {
                    Log.d(TAG, "Failed to find a weapon before timeout");
                    stopBLEScan();
                    handleDisconnect();
                }
            }
        };
        mConnectFailTimer.start();
    }

    private void stopConnectFailTest() {
        if (mConnectFailTimer != null) {
            mConnectFailTimer.cancel();
            mConnectFailTimer = null;
        }
    }

    @SuppressLint("MissingPermission") // Permission is checked before scanning begins.
    private void stopBLEScan() {
        if (mSecondaryScanFinish != null) {
            mWeaponPairingHandler.removeCallbacks(mSecondaryScanFinish);
            mSecondaryScanFinish = null;
        }
        boolean wasSecondary = mScanningSecondary;
        mScanningSecondary = false;
        ScanCallback callback = mLeScanCallback;
        BluetoothLeScanner scanner = mBluetoothLeScanner;
        // Invalidate first, including callbacks dispatched during scanner cleanup.
        mLeScanCallback = null;
        mBluetoothLeScanner = null;
        mScanning = false;
        if (wasSecondary)
            updateSecondGunControls();
        try {
            if (scanner != null && callback != null)
                scanner.stopScan(callback);
        } catch (SecurityException | IllegalStateException e) {
            Log.w(TAG, "Unable to stop Bluetooth scan", e);
        }
    }

    private void resetBluetoothServices() {
        mGunHitHistory[0].reset();
        clearReloadRecovery(false);
        cancelWeaponSyncTriggerHint();
        stopReloadVoiceReminder();
        stopConnectionTest();
        mConnected = false;
        mCommunicating = false;
        resetBatteryLevel(false);
        if (mReloadTimer != null) {
            mReloadTimer.cancel();
            mReloadTimer = null;
        }
        mPendingReloadCommand = null;
        mReloading = RELOADING_STATE_ELIMINATED;
        mTelemetryCharacteristic = null;
        mCommandCharacteristic = null;
        mConfigCharacteristic = null;
        mIdCharacteristic = null;
        if (mBluetoothLeService != null)
            mBluetoothLeService.close();
        if (mBLEServiceBound) {
            try {
                unbindService(mBLEServiceConnection);
            } catch (IllegalArgumentException e) {
                Log.w(TAG, "BLE service was already unbound", e);
            }
        }
        mBLEServiceBound = false;
        mBLEServiceConnection = null;
        mBluetoothLeService = null;
    }

    private String powerupSeatOwner(int id) {
        com.simplecoil.protocol.RoundRoster roster = Globals.getInstance().mRoundRoster;
        com.simplecoil.protocol.RoundRoster.Member member = roster == null ? null : roster.seat(id);
        return member == null ? null : member.identity;
    }

    private int getPlayerDamage(byte playerID) {
        Globals.getmPlayerSettingsSemaphore();
        try {
            Globals.PlayerSettings playerSettings = Globals.getInstance().mPlayerSettings.get(playerID);
            int damage = playerSettings == null ? Globals.DAMAGE_PER_HIT : playerSettings.damage;
            Powerups.Grant boost = mPowerupDoubleDamage.get((int) playerID);
            com.simplecoil.protocol.RoundRoster roster = Globals.getInstance().mRoundRoster;
            com.simplecoil.protocol.RoundRoster.Member member = roster == null ? null : roster.seat(playerID);
            String owner = member == null ? null : member.identity;
            if (boost != null && boost.expiresAt > SystemClock.elapsedRealtime()
                    && (member != null ? member.deaths == boost.sourceLife
                        && owner.equals(mPowerupDoubleDamageOwners.get((int) playerID))
                        : !mUseNetwork && mPowerupDoubleDamageOwners.get((int) playerID) == null)) damage *= 2;
            return damage;
        } finally {
            Globals.getInstance().mPlayerSettingsSemaphore.release();
        }
    }

    private void clearPrimaryReconnectCallback() {
        if (mPrimaryReconnectRunnable != null) {
            mWeaponPairingHandler.removeCallbacks(mPrimaryReconnectRunnable);
            mPrimaryReconnectRunnable = null;
        }
    }

    private void cancelPrimaryReconnect() {
        clearPrimaryReconnectCallback();
        mPrimaryReconnectActive = false;
        mLastPrimaryConnectAttemptAt = 0;
    }

    private void startSavedGunReconnectOnLaunch() {
        if (!mActivityResumed || mBLEServiceBound || mBluetoothLeService != null
                || mCommunicating || mConnected || mScanning || mTriggerPairingActive
                || mCollectingNewWeaponCandidates || mDeviceAddress == null
                || mDeviceAddress.isEmpty())
            return;
        mPrimaryReconnectActive = true;
        schedulePrimaryReconnect();
    }

    private void schedulePrimaryReconnect() {
        if (!mPrimaryReconnectActive || mPrimaryReconnectRunnable != null || !keepGunSessionRunning()
                || mCommunicating || mConnected || mScanning || mTriggerPairingActive
                || mDeviceAddress == null || mDeviceAddress.isEmpty()
                || isFinishing() || isDestroyed())
            return;
        long elapsed = mLastPrimaryConnectAttemptAt == 0 ? GUN_RECONNECT_INTERVAL_MS
                : SystemClock.elapsedRealtime() - mLastPrimaryConnectAttemptAt;
        long delay = Math.max(0, GUN_RECONNECT_INTERVAL_MS - elapsed);
        mPrimaryReconnectRunnable = () -> {
            mPrimaryReconnectRunnable = null;
            if (!mPrimaryReconnectActive || !keepGunSessionRunning() || mCommunicating
                    || mConnected || mScanning || mDeviceAddress == null
                    || mDeviceAddress.isEmpty() || isFinishing() || isDestroyed())
                return;
            if (mBLEServiceBound)
                resetBluetoothServices();
            connectWeapon();
        };
        mWeaponPairingHandler.postDelayed(mPrimaryReconnectRunnable, delay);
    }

    private void handleDisconnect() {
        if (mTriggerPairingActive) {
            probeNextWeaponTrigger();
            return;
        }
        boolean choosingNewWeapon = mCollectingNewWeaponCandidates || mWeaponPairingDialog != null;
        boolean wasCommunicating = mCommunicating;
        if (choosingNewWeapon)
            cancelNewWeaponPairing();
        stopConnectFailTest();
        stopBLEScan();
        // Release the old binding before scanning again. Otherwise finding the
        // blaster calls setupBLEServiceConnection(), which skips an existing binding.
        resetBluetoothServices();
        if (!choosingNewWeapon && mDeviceAddress != null && !mDeviceAddress.isEmpty()) {
            mPrimaryReconnectActive = true;
            schedulePrimaryReconnect();
        } else {
            cancelPrimaryReconnect();
        }
        if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) {
            Log.e(TAG, "blaster disconnected mid-game, retrying saved gun");
            if (isLocalBoss() && mSecondaryCommunicating) {
                // The second boss blaster remains usable while the first reconnects.
                updateSecondGunControls();
            } else {
                showWeaponDisconnect();
            }
            return;
        }
        showConnectLayout();
        mConnectButton.setEnabled(true);
        mReconnectButton.setEnabled(true);
        mDedicatedServerButton.setEnabled(true);
        mQRConnectButton.setEnabled(true);
        TextView connectStatusTV = findViewById(R.id.connect_status_tv);
        if (connectStatusTV != null) connectStatusTV.setText(mPrimaryReconnectActive
                ? R.string.connect_status_reconnecting : R.string.connect_status_not_connected);
        mLastShotCount = 0;
        // A failed gun scan must not remove a player from the shared lobby.
        updateSharedLobby();
        renderLobby();
        if (wasCommunicating)
            playSound(R.raw.eliminated);
    }

    private AlertDialog mBlasterDisconnectDialog = null;

    private void showWeaponDisconnect() {
        if (!mActivityResumed || mBlasterDisconnectDialog != null || isFinishing() || isDestroyed())
            return;
        LayoutInflater li = LayoutInflater.from(getApplicationContext());
        View view = li.inflate(R.layout.blaster_disconnected_dialog, null);

        AlertDialog.Builder alertDialogBuilder = new AlertDialog.Builder(this, R.style.Theme_AppCompat_DayNight_Dialog_Alert);
        alertDialogBuilder.setView(view);

        alertDialogBuilder
                .setCancelable(false)
                .setNegativeButton(R.string.blaster_disconnected_cancel_quit,
                        (dialog, id) -> {
                            cancelPrimaryReconnect();
                            mDeviceAddress = "";
                            quitGame();
                            handleDisconnect();
                            dialog.cancel();
                            mBlasterDisconnectDialog = null;
                        });
        final AlertDialog dialog = alertDialogBuilder.create();
        dialog.setOnDismissListener(ignored -> {
            if (mBlasterDisconnectDialog == dialog)
                mBlasterDisconnectDialog = null;
        });
        mBlasterDisconnectDialog = dialog;
        dialog.show();
    }

    private void hideWeaponDisconnect() {
        if (mBlasterDisconnectDialog != null) {
            mBlasterDisconnectDialog.dismiss();
            mBlasterDisconnectDialog = null;
        }
    }

    private void handleSecondaryGattUpdate(Intent intent) {
        if (!isLocalBoss() || mSecondaryBluetoothLeService == null)
            return;
        String action = intent.getAction();
        if (BluetoothLeService.ACTION_GATT_CONNECTED.equals(action)) {
            mGunHitHistory[1].reset();
            mSecondaryConnected = true;
            mSecondaryCommunicating = false;
            resetBatteryLevel(true);
            if (mSecondaryReconnectRunnable != null) {
                mWeaponPairingHandler.removeCallbacks(mSecondaryReconnectRunnable);
                mSecondaryReconnectRunnable = null;
            }
        } else if (BluetoothLeService.ACTION_GATT_DISCONNECTED.equals(action)) {
            mSecondaryConnected = false;
            clearReloadRecovery(true);
            mSecondaryCommunicating = false;
            resetBatteryLevel(true);
            mSecondaryTelemetryCharacteristic = null;
            mSecondaryCommandCharacteristic = null;
            mSecondaryConfigCharacteristic = null;
            mSecondaryIdCharacteristic = null;
            if (mSecondaryReloadTimer != null) {
                mSecondaryReloadTimer.cancel();
                mSecondaryReloadTimer = null;
            }
            mSecondaryPendingReloadCommand = null;
            mSecondaryReloading = RELOADING_STATE_ELIMINATED;
            Toast.makeText(this, R.string.second_gun_disconnected, Toast.LENGTH_SHORT).show();
            scheduleSecondaryReconnect();
        } else if (BluetoothLeService.ACTION_GATT_SERVICES_DISCOVERED.equals(action)) {
            List<BluetoothGattService> services = mSecondaryBluetoothLeService.getSupportedGattServices();
            if (services == null)
                return;
            for (BluetoothGattService service : services) {
                if (!GattAttributes.RECOIL_MAIN_SERVICE.equals(service.getUuid().toString()))
                    continue;
                mSecondaryTelemetryCharacteristic = service.getCharacteristic(
                        UUID.fromString(GattAttributes.RECOIL_TELEMETRY_UUID));
                mSecondaryCommandCharacteristic = service.getCharacteristic(
                        UUID.fromString(GattAttributes.RECOIL_COMMAND_UUID));
                mSecondaryConfigCharacteristic = service.getCharacteristic(
                        UUID.fromString(GattAttributes.RECOIL_CONFIG_UUID));
                mSecondaryIdCharacteristic = service.getCharacteristic(
                        UUID.fromString(GattAttributes.RECOIL_ID_UUID));
                if (mSecondaryTelemetryCharacteristic != null)
                    mSecondaryBluetoothLeService.setCharacteristicNotification(
                            mSecondaryTelemetryCharacteristic, true);
                if (mSecondaryIdCharacteristic != null)
                    mSecondaryBluetoothLeService.readCharacteristic(mSecondaryIdCharacteristic);
                if (isInitialRoundCountdown()) {
                    mCountdownSecondaryReloadAttempts = 0;
                    startSecondaryReload(RELOADING_STATE_ROUND_START);
                } else if (Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING) {
                    mSecondaryReloading = RELOADING_STATE_NONE;
                    startSecondaryReload(RELOADING_STATE_STARTED);
                } else if (Globals.getInstance().mGameState
                        == Globals.GAME_STATE_ELIMINATED)
                    startSecondaryReload(RELOADING_STATE_ELIMINATED);
                break;
            }
        } else if (BluetoothLeService.TELEMETRY_DATA_AVAILABLE.equals(action)) {
            receiveGunTelemetry(intent, true);
        } else if (BluetoothLeService.ID_DATA_AVAILABLE.equals(action)) {
            mSecondaryBlasterType = intent.getByteExtra(BluetoothLeService.EXTRA_DATA,
                    BLASTER_TYPE_PISTOL);
            mSecondGunBattery.setBlasterType(mSecondaryBlasterType);
            updateGunPowerMode(true);
            updateBatteryDisplay();
            setShotMode(mCurrentShotMode);
        } else if (BluetoothLeService.CHARACTERISTIC_WRITE_FINISHED.equals(action)) {
            handleLowPowerWriteFinished(intent, true);
            handleSecondaryWriteFinished(intent);
        }
        updateSecondGunControls();
    }

    private void handleSecondaryWriteFinished(Intent intent) {
        byte[] completed = intent.getByteArrayExtra(BluetoothLeService.EXTRA_DATA);
        if (!GattAttributes.RECOIL_COMMAND_UUID.equals(
                intent.getStringExtra(BluetoothLeService.EXTRA_UUID))
                || mSecondaryPendingReloadCommand == null
                || !Arrays.equals(mSecondaryPendingReloadCommand, completed))
            return;
        if (intent.getIntExtra(BluetoothLeService.EXTRA_STATUS, BluetoothGatt.GATT_FAILURE)
                != BluetoothGatt.GATT_SUCCESS) {
            if (retryReloadWrite(true, completed)) return;
            abandonReloadWrite(true);
            return;
        }
        mSecondaryPendingReloadCommand = null;
        cancelReloadWriteRetry(true);
        if (mSecondaryReloading == RELOADING_STATE_ROUND_START) {
            finishSecondaryReload();
        } else if (mSecondaryReloading == RELOADING_STATE_STARTED) {
            if (mSecondaryReloadTimer != null)
                mSecondaryReloadTimer.cancel();
            long reloadTime = remainingReloadWait(intent, Globals.getInstance().mReloadTime);
            mSecondaryReloadTimer = new CountDownTimer(reloadTime, Math.max(1L, reloadTime)) {
                @Override public void onTick(long remaining) { }
                @Override public void onFinish() {
                    if (mSecondaryReloadTimer != this)
                        return;
                    mSecondaryReloadTimer = null;
                    mSecondaryReloadWaitFinished = true;
                    finishSecondaryReload();
                }
            };
            mSecondaryReloadTimer.start();
        } else if (mSecondaryReloading == RELOADING_STATE_FINISHING) {
            // The buff can expire between its deadline and the next expiry tick.
            if ((completed[6] & 255) > activeMagazineSize()) {
                programPowerupAmmo(completed[6] & 255, true);
                return;
            }
            mSecondaryReloading = RELOADING_STATE_NONE;
            clearReloadRecovery(true);
            mSecondaryLastShotCount = completed[6];
            publishPeerRuntimeState();
            if (!Globals.getInstance().mReloadOnEmpty)
                playSound(R.raw.reload);
        }
    }

    private void setSecondWeaponTeam() {
        if (!isLocalBoss() || mSecondaryBluetoothLeService == null
                || mSecondaryCommandCharacteristic == null)
            return;
        byte[] command = new byte[20];
        command[0] = mSecondaryCommandID;
        mSecondaryCommandID += COMMAND_ID_INCREMENT;
        command[2] = (byte) 0x80;
        command[4] = Globals.getInstance().mPlayerID;
        mSecondaryCommandCharacteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        mSecondaryBluetoothLeService.writeCharacteristic(mSecondaryCommandCharacteristic, command);
        mSecondaryTeamCommandAt = SystemClock.elapsedRealtime();
    }

    private void startSecondaryReload(int reloadStatus) {
        boolean roundStart = reloadStatus == RELOADING_STATE_ROUND_START;
        boolean superseding = reloadStatus == RELOADING_STATE_ELIMINATED || roundStart;
        if (!superseding && mSecondaryReloading != RELOADING_STATE_NONE)
            return;
        clearReloadRecovery(true);
        mSecondaryOrdinaryReload = reloadStatus == RELOADING_STATE_STARTED;
        if (superseding) {
            if (mSecondaryReloadTimer != null) {
                mSecondaryReloadTimer.cancel();
                mSecondaryReloadTimer = null;
            }
            mSecondaryPendingReloadCommand = null;
            mSecondaryReloading = RELOADING_STATE_ELIMINATED;
        }
        if (mSecondaryBluetoothLeService == null || mSecondaryCommandCharacteristic == null)
            return;
        mSecondaryReloading = reloadStatus;
        if (roundStart) {
            mCountdownSecondaryReloadAttempts++;
            mCountdownSecondaryReloadRetryAt = SystemClock.elapsedRealtime()
                    + COUNTDOWN_RELOAD_RETRY_MS;
        }
        byte[] command = new byte[20];
        command[0] = mSecondaryCommandID;
        mSecondaryCommandID += COMMAND_ID_INCREMENT;
        command[2] = (byte) 0x02;
        command[4] = Globals.getInstance().mPlayerID;
        mSecondaryPendingReloadCommand = command.clone();
        mSecondaryCommandCharacteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        mSecondaryBluetoothLeService.writeCharacteristic(mSecondaryCommandCharacteristic, command);
        updateSecondGunControls();
    }

    private void finishSecondaryReload() {
        finishSecondaryReload(false);
    }

    private void finishSecondaryReload(boolean respawn) {
        if (roundEndReportPending() || hasPowerup(Powerups.EMP) || hasPendingEmpReplay()) return;
        boolean roundStart = mSecondaryReloading == RELOADING_STATE_ROUND_START;
        if ((mSecondaryReloading != RELOADING_STATE_STARTED
                && mSecondaryReloading != RELOADING_STATE_ELIMINATED && !roundStart)
                || mSecondaryBluetoothLeService == null
                || mSecondaryCommandCharacteristic == null
                || (Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING
                    && !(roundStart && isInitialRoundCountdown()))
                || (roundStart && mSecondaryPendingReloadCommand != null))
            return;
        mSecondaryReloading = RELOADING_STATE_FINISHING;
        cancelReloadWriteRetry(true);
        mSecondaryEmptyTriggerCount = 0;
        byte[] command = new byte[20];
        command[0] = mSecondaryCommandID;
        mSecondaryCommandID += COMMAND_ID_INCREMENT;
        command[2] = (byte) 0x04;
        command[4] = Globals.getInstance().mPlayerID;
        command[5] = WEAPON_PROFILE;
        command[6] = (byte) activeMagazineSize();
        if (respawn)
            mGunHitHistory[1].onRespawnRefill(command[0], SystemClock.elapsedRealtime());
        mSecondaryPendingReloadCommand = command.clone();
        mSecondaryCommandCharacteristic.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        mSecondaryBluetoothLeService.writeCharacteristic(mSecondaryCommandCharacteristic, command);
        updateSecondGunControls();
    }

    // Handles various events fired by the BLE Service.
    private final BroadcastReceiver mGattUpdateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!mGattReceiverRegistered || isFinishing() || isDestroyed() || intent == null)
                return;
            if (intent.hasExtra(BluetoothLeService.EXTRA_CONNECTION_ID)) {
                BluetoothLeService service = intent.getIntExtra(BluetoothLeService.EXTRA_WEAPON_SLOT, 0) == 1
                        ? mSecondaryBluetoothLeService : mBluetoothLeService;
                if (service == null || !service.isCurrentConnectionEvent(intent))
                    return;
            }
            if (intent.getIntExtra(BluetoothLeService.EXTRA_WEAPON_SLOT, 0) == 1) {
                handleSecondaryGattUpdate(intent);
                return;
            }
            final String action = intent.getAction();
            if (BluetoothLeService.ACTION_GATT_CONNECTED.equals(action)) {
                mGunHitHistory[0].reset();
                mConnected = true;
                mCommunicating = false; // When we receive the first packet, we'll switch layouts
                resetBatteryLevel(false);
                scheduleWeaponSyncTriggerHint();
                if (!mTriggerPairingActive) {
                    TextView status = findViewById(R.id.connect_status_tv);
                    if (status != null)
                        status.setText(R.string.connect_status_communicating);
                }
                startConnectionTest();
            } else if (BluetoothLeService.ACTION_GATT_DISCONNECTED.equals(action)) {
                if (mTriggerPairingActive)
                    probeNextWeaponTrigger();
                else if (mBluetoothLeService != null || mConnected || mCommunicating)
                    handleDisconnect();
            } else if (BluetoothLeService.ACTION_GATT_SERVICES_DISCOVERED.equals(action)) {
                // Show all the supported services and characteristics on the user interface.
                //displayGattServices(mBluetoothLeService.getSupportedGattServices());
                //Log.d(TAG, "services discovered!");
                TextView connectStatusTV = findViewById(R.id.connect_status_tv);
                if (connectStatusTV != null && !mTriggerPairingActive)
                    connectStatusTV.setText(mWeaponSyncTriggerHintShown
                            ? R.string.connect_status_hold_trigger
                            : R.string.connect_status_communicating);
                BluetoothLeService bluetoothLeService = mBluetoothLeService;
                if (bluetoothLeService == null) {
                    Log.w(TAG, "Ignoring service discovery after BLE service reset");
                    return;
                }
                List<BluetoothGattService> supportedGattServices = bluetoothLeService.getSupportedGattServices();
                if (supportedGattServices == null) {
                    Log.w(TAG, "Ignoring service discovery after GATT close");
                    return;
                }
                for (BluetoothGattService gattService : supportedGattServices) {
                    Log.d(TAG, "service: " + gattService.getUuid().toString());
                    if (gattService.getUuid().toString().equals(GattAttributes.RECOIL_MAIN_SERVICE)) {
                        Log.d(TAG, "Found Recoil Main Service");
                        mTelemetryCharacteristic = gattService.getCharacteristic(UUID.fromString(GattAttributes.RECOIL_TELEMETRY_UUID));
                        if (mTelemetryCharacteristic != null) {
                            bluetoothLeService.setCharacteristicNotification(mTelemetryCharacteristic, true);
                        } else {
                            Log.e(TAG, "Failed to find Telemetry characteristic");
                            return;
                        }
                        mCommandCharacteristic = gattService.getCharacteristic(UUID.fromString(GattAttributes.RECOIL_COMMAND_UUID));
                        mConfigCharacteristic = gattService.getCharacteristic(UUID.fromString(GattAttributes.RECOIL_CONFIG_UUID));
                        mIdCharacteristic = gattService.getCharacteristic(UUID.fromString(GattAttributes.RECOIL_ID_UUID));
                        if (mTriggerPairingActive) {
                            // Notifications are all a probe needs. Avoid changing
                            // settings or announcing the type of an unselected gun.
                            return;
                        }
                        if (mIdCharacteristic != null) {
                            bluetoothLeService.readCharacteristic(mIdCharacteristic); // to get the blaster type, rifle or pistol
                        } else {
                            Log.d(TAG, "failed to find ID characteristic");
                        }
                        if (Globals.getInstance().mGameState == Globals.GAME_STATE_NONE)
                            playSound(R.raw.spawn);
                        else {
                            if (isInitialRoundCountdown()) {
                                mCountdownPrimaryReloadAttempts = 0;
                                startPrimaryRoundStartReload();
                            } else if (Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING) {
                                mReloading = RELOADING_STATE_NONE;
                                startReload();
                            } else {
                                startReload(RELOADING_STATE_ELIMINATED);
                            }
                            hideWeaponDisconnect();
                        }
                    }
                }
            } else if (BluetoothLeService.TELEMETRY_DATA_AVAILABLE.equals(action)) {
                receiveGunTelemetry(intent, false);
            } else if (BluetoothLeService.ID_DATA_AVAILABLE.equals(action)) {
                mBlasterType = intent.getByteExtra(BluetoothLeService.EXTRA_DATA, BLASTER_TYPE_PISTOL);
                mGunBattery.setBlasterType(mBlasterType);
                updateGunPowerMode(false);
                updateBatteryDisplay();
                if (mBlasterType == BLASTER_TYPE_RIFLE) {
                    Toast.makeText(getApplicationContext(), getString(R.string.rifle_detected_toast, mDeviceAddress), Toast.LENGTH_LONG).show();

                } else {
                    // We'll automatically assume that this is a pistol
                    Toast.makeText(getApplicationContext(), getString(R.string.pistol_detected_toast, mDeviceAddress), Toast.LENGTH_LONG).show();
                }
                // Telemetry may have already configured the blaster before its type was known.
                setShotMode(mCurrentShotMode);
            } else if (BluetoothLeService.CHARACTERISTIC_WRITE_FINISHED.equals(action)) {
                handleLowPowerWriteFinished(intent, false);
                byte[] completedCommand = intent.getByteArrayExtra(BluetoothLeService.EXTRA_DATA);
                if (!GattAttributes.RECOIL_COMMAND_UUID.equals(intent.getStringExtra(BluetoothLeService.EXTRA_UUID))
                        || mPendingReloadCommand == null
                        || !Arrays.equals(mPendingReloadCommand, completedCommand))
                    return;
                if (intent.getIntExtra(BluetoothLeService.EXTRA_STATUS, BluetoothGatt.GATT_FAILURE)
                        != BluetoothGatt.GATT_SUCCESS) {
                    if (retryReloadWrite(false, completedCommand)) return;
                    Log.w(TAG, "Reload command failed after recovery; allow another reload attempt");
                    abandonReloadWrite(false);
                    return;
                }
                mPendingReloadCommand = null;
                cancelReloadWriteRetry(false);
                if (mReloading == RELOADING_STATE_ROUND_START) {
                    finishReload();
                } else if (mReloading == RELOADING_STATE_STARTED) {
                    // Using a timer here so we can cancel it if the player is eliminated while waiting to reload
                    if (mReloadTimer != null)
                        mReloadTimer.cancel();
                    long reloadTime = remainingReloadWait(intent, activeReloadTime());
                    mReloadTimer = new CountDownTimer(reloadTime, Math.max(1L, reloadTime)) {
                        public void onTick(long millisUntilFinished) { /* do nothing */ }
                        public void onFinish() {
                            if (mReloadTimer != this)
                                return;
                            mReloadTimer = null;
                            mReloadWaitFinished = true;
                            finishReload();
                        }
                    };
                    // A zero-duration timer calls onFinish() inside start(). It must already
                    // own this field before the callback checks its identity.
                    mReloadTimer.start();
                } else if (mReloading == RELOADING_STATE_FINISHING) {
                    if ((completedCommand[6] & 255) > activeMagazineSize()) {
                        programPowerupAmmo(completedCommand[6] & 255, false);
                        return;
                    }
                    mReloading = RELOADING_STATE_NONE;
                    clearReloadRecovery(false);
                    setShotsRemaining(completedCommand[6]);
                    hideReloadProgress();
                    if (!Globals.getInstance().mReloadOnEmpty)
                        playSound(R.raw.reload);
                    Log.d(TAG, "Reload finished");
                }
            }
        }
    };

    private static IntentFilter makeGattUpdateIntentFilter() {
        final IntentFilter intentFilter = new IntentFilter();
        intentFilter.addAction(BluetoothLeService.ACTION_GATT_CONNECTED);
        intentFilter.addAction(BluetoothLeService.ACTION_GATT_DISCONNECTED);
        intentFilter.addAction(BluetoothLeService.ACTION_GATT_SERVICES_DISCOVERED);
        intentFilter.addAction(BluetoothLeService.TELEMETRY_DATA_AVAILABLE);
        intentFilter.addAction(BluetoothLeService.ID_DATA_AVAILABLE);
        intentFilter.addAction(BluetoothLeService.CHARACTERISTIC_WRITE_FINISHED);
        return intentFilter;
    }

    private void startConnectionTest() {
        // This is a looping handler that checks to see if the tagger has disconnected
        mCommunicating = false;
        mConnectionTest = false;
        if (connectionTestHandler == null)
            connectionTestHandler = new Handler(Looper.getMainLooper());
        connectionTestHandler.removeCallbacksAndMessages(null);
        mConnectionTestRunnable = new Runnable(){
            public void run(){
                if (!mConnected)
                    return;
                // The service timestamps valid telemetry at the radio callback,
                // including while this screen is busy or in the background.
                if (mBluetoothLeService != null && mBluetoothLeService.monitorsConnectionHealth()) {
                    mConnectionTest = false;
                    connectionTestHandler.postDelayed(this, CONNECTION_TEST_INTERVAL_MILLISECONDS);
                    return;
                }
                if (!mConnectionTest) {
                    Log.d(TAG, "Connection test reports disconnect!");
                    handleDisconnect();
                    return;
                }
                mConnectionTest = false;
                connectionTestHandler.postDelayed(this, CONNECTION_TEST_INTERVAL_MILLISECONDS);
            }
        };
        connectionTestHandler.postDelayed(mConnectionTestRunnable, CONNECTION_TEST_INTERVAL_MILLISECONDS);
    }

    private void vibrateOnHit() {
        Globals globals = Globals.getInstance();
        if ((!globals.mTournamentMode && !globals.mVibrateOnHit) || vibrator == null)
            return;
        try {
            vibrator.vibrate(HIT_VIBRATE_DURATION_MILLISECONDS);
        } catch (SecurityException e) {
            Log.w(TAG, "Unable to vibrate for a hit", e);
        }
    }

    private void stopConnectionTest() {
        if (connectionTestHandler != null)
            connectionTestHandler.removeCallbacksAndMessages(null);
        mConnectionTestRunnable = null;
        mConnectionTest = false;
    }

    private void initializeSoundPool() {
        synchronized (mSoundLock) {
            if (mSoundPool != null)
                return;
            AudioAttributes attributes = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build();
            SoundPool soundPool = new SoundPool.Builder()
                    .setMaxStreams(6)
                    .setAudioAttributes(attributes)
                    .build();
            soundPool.setOnLoadCompleteListener((pool, soundID, status) -> {
                synchronized (mSoundLock) {
                    if (pool == mSoundPool && status == 0)
                        mLoadedSoundIds.put(soundID, true);
                }
            });
            mSoundPool = soundPool;
            for (int resource : SOUND_RESOURCES) {
                int soundID = soundPool.load(this, resource, 1);
                if (soundID != 0)
                    mSoundIds.put(resource, soundID);
            }
        }
    }

    /** Raise the media stream used by the game's effects and spoken countdown. */
    private void setGameVolumeToMaximum() {
        try {
            AudioManager audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (audioManager == null)
                return;
            int maximum = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            if (maximum > 0)
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, maximum, 0);
            int alarmMaximum = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM);
            if (alarmMaximum > 0)
                audioManager.setStreamVolume(AudioManager.STREAM_ALARM, alarmMaximum, 0);
        } catch (RuntimeException e) {
            // Audio controls must never prevent the round itself from starting.
            Log.w(TAG, "Unable to raise game media volume", e);
        }
    }

    /** The carrier stays unmistakably audible until the flag is scored or dropped. */
    private void startFlagSiren() {
        if (mFlagSiren != null && mFlagSiren.isPlaying())
            return;
        stopFlagSiren();
        setGameVolumeToMaximum();
        Uri alarm = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
        if (alarm == null)
            alarm = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
        if (alarm == null)
            return;
        MediaPlayer player = new MediaPlayer();
        try {
            player.setAudioStreamType(AudioManager.STREAM_ALARM);
            player.setDataSource(this, alarm);
            player.setLooping(true);
            player.setVolume(1.0f, 1.0f);
            player.prepare();
            player.start();
            mFlagSiren = player;
        } catch (Exception e) {
            player.release();
            Log.w(TAG, "Unable to play the flag-carrier siren", e);
        }
    }

    private void stopFlagSiren() {
        MediaPlayer player = mFlagSiren;
        mFlagSiren = null;
        if (player == null)
            return;
        try {
            player.stop();
        } catch (RuntimeException ignored) {
            // Releasing below is sufficient if Android already stopped it.
        }
        player.release();
    }

    private void releaseSoundPool() {
        synchronized (mSoundLock) {
            if (mSoundPool != null)
                mSoundPool.release();
            mSoundPool = null;
            mSoundIds.clear();
            mLoadedSoundIds.clear();
        }
    }

    /** Pre-warm the system speech engine so the first spoken "10" is not late. */
    private void initializeCountdownSpeech() {
        if (mCountdownSpeech != null)
            return;
        try {
            mCountdownSpeech = new TextToSpeech(getApplicationContext(), status -> {
                try {
                    TextToSpeech speech = mCountdownSpeech;
                    if (status != TextToSpeech.SUCCESS || speech == null) {
                        Log.w(TAG, "Game-start speech is unavailable");
                        return;
                    }
                    int languageStatus = speech.setLanguage(Locale.getDefault());
                    if (languageStatus == TextToSpeech.LANG_MISSING_DATA
                            || languageStatus == TextToSpeech.LANG_NOT_SUPPORTED) {
                        Log.w(TAG, "Game-start speech language is unavailable");
                        return;
                    }
                    synchronized (mPendingVoicePrompts) {
                        if (mCountdownSpeech != speech)
                            return;
                        configureAnnouncementSpeech(speech);
                        mCountdownSpeechReady = true;
                        prepareGameStartClosingAudio(speech);
                        while (!mPendingVoicePrompts.isEmpty())
                            speakRoundVoicePrompt(mPendingVoicePrompts.removeFirst());
                    }
                    if (mStartGameTimer
                            && Globals.getInstance().mGameState == Globals.GAME_STATE_ELIMINATED)
                        announceGameStartCountdown(gameStartRemaining());
                    if (mRespawnQrVoiceReminderActive)
                        scheduleRespawnQrVoiceReminder(0);
                    if (mReloadVoiceReminderActive)
                        scheduleReloadVoiceReminder(0);
                } catch (RuntimeException e) {
                    mCountdownSpeechReady = false;
                    Log.w(TAG, "Unable to prepare game-start speech", e);
                }
            });
        } catch (RuntimeException e) {
            // Text-to-speech is a convenience.  A missing or broken system
            // engine must never stop a game from starting.
            Log.w(TAG, "Unable to initialize game-start speech", e);
            mCountdownSpeech = null;
            mCountdownSpeechReady = false;
        }
    }

    private void configureAnnouncementSpeech(TextToSpeech speech) {
        mDefaultSpeechVoice = null;
        mKillStreakSpeechVoice = null;
        mBundledAnnouncementAudioKeys = BundledAnnouncementAudio.register(this, speech, Locale.getDefault());
        if (mBundledAnnouncementAudioKeys.size() == BundledAnnouncementAudio.count()) {
            Log.i(TAG, "English game-over and kill-streak recordings registered");
            return;
        }
        // Keep translated prompts in their own language. Only the English
        // streak jokes use the optional British male fallback voice.
        if (!"en".equals(Locale.getDefault().getLanguage())) return;
        try {
            mDefaultSpeechVoice = speech.getVoice();
            if (mDefaultSpeechVoice == null) return;
            java.util.Set<Voice> voices = speech.getVoices();
            if (voices == null) return;
            java.util.List<SpeechVoicePreference.Candidate> choices = new java.util.ArrayList<>();
            for (Voice voice : voices) {
                if (voice != null) choices.add(new SpeechVoicePreference.Candidate(voice.getName(),
                        voice.getLocale(), voice.getQuality(), voice.getLatency(),
                        voice.isNetworkConnectionRequired(), voice.getFeatures()));
            }
            SpeechVoicePreference.Candidate selected = SpeechVoicePreference.britishMale(
                    speech.getDefaultEngine(), choices);
            if (selected != null) {
                for (Voice voice : voices)
                    if (voice != null && selected.name.equals(voice.getName())) {
                        mKillStreakSpeechVoice = voice;
                        break;
                    }
            }
            Log.i(TAG, mKillStreakSpeechVoice == null
                    ? "No installed offline British male voice; kill streaks use the current voice"
                    : "Kill-streak voice: " + mKillStreakSpeechVoice.getName());
        } catch (RuntimeException e) {
            // Voice enumeration is optional even on devices with working TTS.
            mKillStreakSpeechVoice = null;
            Log.w(TAG, "Unable to select a British male kill-streak voice", e);
        }
    }

    private int speakGameText(TextToSpeech speech, CharSequence text, float rate,
                              int queueMode, String utteranceId, boolean bundledPrompt) {
        synchronized (mPendingVoicePrompts) {
            if (speech != mCountdownSpeech || !mCountdownSpeechReady) return TextToSpeech.ERROR;
            String audioKey = bundledPrompt ? mBundledAnnouncementAudioKeys.get(text.toString()) : null;
            if (audioKey != null) {
                try {
                    int result = speech.speak(audioKey, queueMode,
                            BundledAnnouncementAudio.parameters(utteranceId), utteranceId);
                    if (result == TextToSpeech.SUCCESS) return result;
                } catch (RuntimeException e) {
                    Log.w(TAG, "Bundled announcement unavailable; falling back to speech", e);
                }
                // A rejected clip must not silence the announcement or change other
                // announcements. Retry real text, never synthesize a private key.
                mBundledAnnouncementAudioKeys.remove(text.toString());
            }
            boolean restoreVoice = KILL_STREAK_UTTERANCE_ID.equals(utteranceId)
                    && mDefaultSpeechVoice != null && mKillStreakSpeechVoice != null
                    && !mDefaultSpeechVoice.equals(mKillStreakSpeechVoice);
            try {
                if (restoreVoice) {
                    try {
                        if (speech.setVoice(mKillStreakSpeechVoice) != TextToSpeech.SUCCESS)
                            mKillStreakSpeechVoice = null;
                    } catch (RuntimeException e) {
                        mKillStreakSpeechVoice = null;
                        Log.w(TAG, "British male voice unavailable; using the current voice", e);
                    }
                    if (mKillStreakSpeechVoice == null) {
                        restoreDefaultSpeechVoice(speech);
                        restoreVoice = false;
                    }
                }
                speech.setSpeechRate(rate);
                // Android snapshots the voice with this queued utterance. One
                // engine/queue preserves the preceding kill cue and 1s silence.
                return speech.speak(text, queueMode, null, utteranceId);
            } finally {
                if (restoreVoice) restoreDefaultSpeechVoice(speech);
            }
        }
    }

    private void restoreDefaultSpeechVoice(TextToSpeech speech) {
        try {
            if (speech.setVoice(mDefaultSpeechVoice) == TextToSpeech.SUCCESS) return;
        } catch (RuntimeException e) {
            Log.w(TAG, "Unable to restore the normal game voice", e);
        }
        mKillStreakSpeechVoice = null;
        try { speech.setLanguage(Locale.getDefault()); }
        catch (RuntimeException e) { Log.w(TAG, "Unable to restore the game speech language", e); }
    }

    private void resetGameStartCountdownSpeech() {
        cancelScheduledGameStartClosingVoice();
        mRoundStartVoicePending = false;
        if (mGameStartClosingAudio != null) mGameStartClosingAudio.stop();
        synchronized (mPendingVoicePrompts) {
            mLastSpokenGameStartSecond = Integer.MAX_VALUE;
            mPendingVoicePrompts.clear();
            if (mCountdownSpeech != null) {
                try {
                    mCountdownSpeech.stop();
                } catch (RuntimeException e) {
                    Log.w(TAG, "Unable to stop game-start speech", e);
                }
            }
        }
    }

    private void shutdownCountdownSpeech() {
        mGameStartClosingPreparationGeneration++;
        cancelScheduledGameStartClosingVoice();
        mRoundStartVoicePending = false;
        if (mGameStartClosingAudio != null) {
            mGameStartClosingAudio.close();
            mGameStartClosingAudio = null;
        }
        mGameStartClosingDurationMs = GameStartCountdown.ENDING_VOICE_MS;
        stopRespawnQrVoiceReminder();
        stopReloadVoiceReminder();
        stopInactivityVoiceReminder();
        TextToSpeech speech;
        synchronized (mPendingVoicePrompts) {
            speech = mCountdownSpeech;
            mCountdownSpeech = null;
            mCountdownSpeechReady = false;
            mDefaultSpeechVoice = null;
            mKillStreakSpeechVoice = null;
            mBundledAnnouncementAudioKeys.clear();
            mLastSpokenGameStartSecond = Integer.MAX_VALUE;
            mPendingVoicePrompts.clear();
        }
        if (speech != null) {
            try {
                speech.stop();
                speech.shutdown();
            } catch (RuntimeException e) {
                Log.w(TAG, "Unable to shut down game-start speech", e);
            }
        }
    }

    private long synchronizedStartRemaining() {
        return Math.max(0, mSynchronizedStartAt - SystemClock.elapsedRealtime());
    }

    private long gameStartRemaining() {
        return Math.max(0, (mHasSynchronizedStart ? mSynchronizedStartAt : mLocalGameStartAt)
                - SystemClock.elapsedRealtime());
    }

    /** Render once so the translated closing line ends at the shared play deadline. */
    private void prepareGameStartClosingAudio(TextToSpeech speech) {
        if (mGameStartClosingAudio != null) mGameStartClosingAudio.close();
        mGameStartClosingDurationMs = GameStartCountdown.ENDING_VOICE_MS;
        final long preparation = ++mGameStartClosingPreparationGeneration;
        final CountdownClosingAudio audio = new CountdownClosingAudio(this, speech,
                getString(R.string.game_start_countdown_finished_voice_prompt), () -> {
            if (preparation != mGameStartClosingPreparationGeneration
                    || mCountdownSpeech != speech || mGameStartClosingAudio == null
                    || !mGameStartClosingAudio.isReady()) return;
            mGameStartClosingDurationMs = mGameStartClosingAudio.durationMillis();
            if (mStartGameTimer && Globals.getInstance().mGameState == Globals.GAME_STATE_ELIMINATED)
                announceGameStartCountdown(gameStartRemaining());
        });
        mGameStartClosingAudio = audio;
        audio.prepare();
    }

    private void cancelScheduledGameStartClosingVoice() {
        if (mGameStartClosingVoice != null)
            mCombatFeedbackHandler.removeCallbacks(mGameStartClosingVoice);
        mGameStartClosingVoice = null;
        mGameStartClosingVoiceAt = -1;
    }

    private void scheduleGameStartClosingVoice(long remaining) {
        long delay = GameStartCountdown.closingVoiceDelayMillis(remaining, mGameStartClosingDurationMs);
        if (delay == 0) {
            cancelScheduledGameStartClosingVoice();
            playGameStartClosingVoice();
            return;
        }
        long target = SystemClock.elapsedRealtime() + delay;
        // Timer ticks must not keep postponing the same already scheduled line.
        if (mGameStartClosingVoice != null && Math.abs(target - mGameStartClosingVoiceAt) <= 2)
            return;
        cancelScheduledGameStartClosingVoice();
        final long generation = mGameControlGeneration;
        mGameStartClosingVoiceAt = target;
        mGameStartClosingVoice = new Runnable() {
            @Override public void run() {
                if (mGameStartClosingVoice != this) return;
                mGameStartClosingVoice = null;
                mGameStartClosingVoiceAt = -1;
                if (generation != mGameControlGeneration || !mStartGameTimer
                        || Globals.getInstance().mGameState != Globals.GAME_STATE_ELIMINATED) return;
                // A host-clock refinement can move the target while this callback waits.
                scheduleGameStartClosingVoice(gameStartRemaining());
            }
        };
        mCombatFeedbackHandler.postDelayed(mGameStartClosingVoice, delay);
    }

    private void playGameStartClosingVoice() {
        if (mLastSpokenGameStartSecond == 0) return;
        mLastSpokenGameStartSecond = 0;
        final long generation = mGameControlGeneration;
        CountdownClosingAudio audio = mGameStartClosingAudio;
        if (audio != null && audio.isReady()) {
            // The prepared clip has no synthesis/queue wait. Stop the preceding
            // number before playing it on the same media stream as the game.
            if (mCountdownSpeech != null) {
                try { mCountdownSpeech.stop(); }
                catch (RuntimeException e) { Log.w(TAG, "Unable to stop countdown number", e); }
            }
            if (audio.play(() -> {
                if (generation == mGameControlGeneration && mRoundStartVoicePending
                        && Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING) {
                    mRoundStartVoicePending = false;
                    speakRoundVoicePrompt(R.string.game_start_voice_prompt);
                }
            })) return;
        }
        // Missing/broken speech must never move the authoritative game deadline.
        speakRoundVoicePrompt(R.string.game_start_countdown_finished_voice_prompt);
    }

    /** Speak each Mississippi once, anchored to the start deadline rather than timer ticks. */
    private void announceGameStartCountdown(long millisUntilStart) {
        int number = GameStartCountdown.numberForRemainingMillis(millisUntilStart);
        if (number > 0 && mGameStartClosingVoice != null)
            cancelScheduledGameStartClosingVoice();
        if (number > GameStartCountdown.SPOKEN_MAX || number >= mLastSpokenGameStartSecond)
            return;
        if (number == 0) {
            // Fill the end of the closing slot, not its beginning. A faster
            // voice must not leave a silent gap before everyone can play.
            scheduleGameStartClosingVoice(millisUntilStart);
            return;
        }
        if (mCountdownSpeech == null)
            initializeCountdownSpeech();
        TextToSpeech speech = mCountdownSpeech;
        if (!mCountdownSpeechReady || speech == null)
            return;
        try {
            int result = speakGameText(speech,
                    getString(R.string.game_start_mississippi_voice_prompt, number),
                    1.0f, TextToSpeech.QUEUE_FLUSH,
                    GAME_START_COUNTDOWN_UTTERANCE_ID, false);
            if (result == TextToSpeech.SUCCESS)
                mLastSpokenGameStartSecond = number;
        } catch (RuntimeException e) {
            Log.w(TAG, "Unable to speak game-start countdown", e);
        }
    }

    private void announceRoundStart() {
        cancelScheduledGameStartClosingVoice();
        if (mGameStartClosingAudio != null && mGameStartClosingAudio.isPlaying()) {
            mRoundStartVoicePending = true;
            return;
        }
        speakRoundVoicePrompt(R.string.game_start_voice_prompt);
    }

    private void announceRoundEnd(GameOutcome.Result result) {
        speakRoundVoicePrompt(result == GameOutcome.Result.TIED
                ? R.string.game_end_tied_voice_prompt
                : result == GameOutcome.Result.WON ? R.string.game_end_won_voice_prompt
                : R.string.game_end_lost_voice_prompt);
    }

    private void announceKillStreak() {
        int prompt = mKillStreakVoice.recordKill();
        if (prompt != 0)
            speakRoundVoicePrompt(prompt);
    }

    private void speakRoundVoicePrompt(int prompt) {
        if (mCountdownSpeech == null)
            initializeCountdownSpeech();
        synchronized (mPendingVoicePrompts) {
            TextToSpeech speech = mCountdownSpeech;
            if (!mCountdownSpeechReady || speech == null) {
                mPendingVoicePrompts.addLast(prompt);
                return;
            }
            try {
                boolean endPrompt = prompt == R.string.game_end_won_voice_prompt
                        || prompt == R.string.game_end_lost_voice_prompt
                        || prompt == R.string.game_end_tied_voice_prompt;
                boolean killCue = prompt == R.string.enemy_destroyed_voice_prompt;
                boolean killStreakPrompt = KillStreakVoice.isStreakPrompt(prompt);
                boolean roundStartPrompt = prompt == R.string.game_start_voice_prompt;
                boolean countdownFinishedPrompt =
                        prompt == R.string.game_start_countdown_finished_voice_prompt;
                boolean powerupPrompt = PowerupPresentation.isVoice(prompt);
                if (killStreakPrompt) {
                    // The kill cue is queued immediately before this line. Queue
                    // silence after that utterance so the joke does not run into
                    // "Enemy Destroyed", regardless of its actual speech length.
                    speech.playSilentUtterance(KILL_STREAK_FOLLOWUP_DELAY_MS,
                            TextToSpeech.QUEUE_ADD, KILL_STREAK_PAUSE_UTTERANCE_ID);
                }
                speakGameText(speech, getString(prompt), killCue ? 1.5f : 1.0f,
                        endPrompt ? TextToSpeech.QUEUE_FLUSH
                                : TextToSpeech.QUEUE_ADD,
                        endPrompt ? ROUND_END_UTTERANCE_ID
                                : killCue ? ENEMY_DESTROYED_UTTERANCE_ID
                                : roundStartPrompt ? ROUND_START_UTTERANCE_ID
                                : countdownFinishedPrompt ? GAME_START_COUNTDOWN_FINISHED_UTTERANCE_ID
                                : powerupPrompt ? "simplecoil-powerup"
                                : prompt == R.string.powerup_airstrike_eliminated_voice
                                ? "simplecoil-airstrike-eliminated"
                                : KILL_STREAK_UTTERANCE_ID, killStreakPrompt || endPrompt);
            } catch (RuntimeException e) {
                Log.w(TAG, "Unable to speak round announcement", e);
            }
        }
    }

    /** Repeat the right team QR instruction only while check-in or respawn is pending. */
    private boolean shouldAnnounceRespawnQrReminder() {
        return mRespawnQrVoiceReminderActive && mActivityResumed
                && ((!mRespawnQrRequestPending && isTeamQrRespawnActive())
                || isBalancedQrCheckInPending());
    }

    private void startRespawnQrVoiceReminder() {
        if (!mActivityResumed || mRespawnQrVoiceReminderActive
                || (mRespawnQrRequestPending || !isTeamQrRespawnActive())
                && !isBalancedQrCheckInPending())
            return;
        mRespawnQrVoiceReminderActive = true;
        scheduleRespawnQrVoiceReminder(0);
    }

    private void scheduleRespawnQrVoiceReminder(long delayMillis) {
        if (!shouldAnnounceRespawnQrReminder())
            return;
        mCombatFeedbackHandler.removeCallbacks(mRespawnQrVoiceReminder);
        mCombatFeedbackHandler.postDelayed(mRespawnQrVoiceReminder, delayMillis);
    }

    private void stopRespawnQrVoiceReminder() {
        boolean wasActive = mRespawnQrVoiceReminderActive;
        mRespawnQrVoiceReminderActive = false;
        mCombatFeedbackHandler.removeCallbacks(mRespawnQrVoiceReminder);
        if (wasActive && mCountdownSpeech != null) {
            try {
                mCountdownSpeech.stop();
            } catch (RuntimeException e) {
                Log.w(TAG, "Unable to stop respawn QR reminder", e);
            }
        }
    }

    private void announceRespawnQrReminder() {
        if (mCountdownSpeech == null)
            initializeCountdownSpeech();
        TextToSpeech speech = mCountdownSpeech;
        if (!mCountdownSpeechReady || speech == null)
            return;
        try {
            boolean respawning = isTeamQrRespawnActive();
            int team = respawning ? mRespawnQrTeam
                    : Globals.getInstance().calcNetworkTeam(Globals.getInstance().mPlayerID);
            String prompt = respawning && Globals.getInstance().mInfectionMode
                    ? getString(R.string.infection_scan_zombie_base)
                    : getString(respawning ? R.string.respawn_qr_voice_prompt
                            : R.string.balanced_check_in_voice_prompt, team);
            speakGameText(speech, prompt, 1.0f, TextToSpeech.QUEUE_FLUSH,
                    RESPAWN_QR_VOICE_REMINDER_UTTERANCE_ID, false);
        } catch (RuntimeException e) {
            // Speech is purely a prompt; a broken system engine must not
            // interfere with QR respawning.
            Log.w(TAG, "Unable to speak respawn QR reminder", e);
        }
    }

    private boolean shouldAnnounceReloadReminder() {
        return mReloadVoiceReminderActive
                && Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING
                && mReloading != RELOADING_STATE_ELIMINATED
                && (mLastShotCount & 0xff) == 0;
    }

    private void startReloadVoiceReminder() {
        if (mReloadVoiceReminderActive
                || Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING
                || mReloading == RELOADING_STATE_ELIMINATED
                || (mLastShotCount & 0xff) != 0)
            return;
        mReloadVoiceReminderActive = true;
        scheduleReloadVoiceReminder(0);
    }

    private void scheduleReloadVoiceReminder(long delayMillis) {
        if (!shouldAnnounceReloadReminder())
            return;
        mCombatFeedbackHandler.removeCallbacks(mReloadVoiceReminder);
        mCombatFeedbackHandler.postDelayed(mReloadVoiceReminder, delayMillis);
    }

    private void stopReloadVoiceReminder() {
        mReloadVoiceReminderActive = false;
        mCombatFeedbackHandler.removeCallbacks(mReloadVoiceReminder);
    }

    private void announceReloadReminder() {
        if (mCountdownSpeech == null)
            initializeCountdownSpeech();
        TextToSpeech speech = mCountdownSpeech;
        if (!mCountdownSpeechReady || speech == null)
            return;
        try {
            speakGameText(speech, getString(R.string.reload_voice_prompt), 1.0f, TextToSpeech.QUEUE_ADD,
                    RELOAD_VOICE_REMINDER_UTTERANCE_ID, false);
        } catch (RuntimeException e) {
            Log.w(TAG, "Unable to speak reload reminder", e);
        }
    }

    private boolean shouldAnnounceInactivityReminder() {
        return mInactivityReminderActive && mActivityResumed && !mStartGameTimer
                && Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING
                && mHealth > 0;
    }

    private void startInactivityVoiceReminder() {
        if (mStartGameTimer || Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING
                || mHealth <= 0)
            return;
        mInactivityReminderActive = true;
        long now = SystemClock.elapsedRealtime();
        mStationaryGpsTracker.reset();
        updateStationaryGpsTracking(now);
        mInactivityUsesGps = hasReliableInactivityGps(now);
        mInactivityGpsLatitude = mLastGpsLatitude;
        mInactivityGpsLongitude = mLastGpsLongitude;
        mInactivityGpsAccuracyMeters = mInactivityUsesGps ? mLastGpsAccuracyMeters : Float.NaN;
        mInactivityLastGpsSampleElapsedMs = mInactivityUsesGps ? mLastGpsFixElapsedMs : -1;
        resetInactivityDelay(now);
    }

    private boolean hasReliableInactivityGps(long now) {
        return Globals.getInstance().mUseGPS
                && Globals.isValidCoordinates(mLastGpsLongitude, mLastGpsLatitude)
                && mLastGpsHasAccuracy && mLastGpsHasMeasurementTime
                && InactivityGpsPolicy.isReliable(LocationManager.GPS_PROVIDER.equals(mLastGpsProvider),
                        mLastGpsAccuracyMeters, mLastGpsFixElapsedMs, now);
    }

    private boolean refreshInactivityGpsMode(long now) {
        boolean useGps = hasReliableInactivityGps(now);
        if (!useGps) mStationaryGpsTracker.reset();
        if (useGps != mInactivityUsesGps) {
            mInactivityUsesGps = useGps;
            mInactivityGpsLatitude = mLastGpsLatitude;
            mInactivityGpsLongitude = mLastGpsLongitude;
            mInactivityGpsAccuracyMeters = useGps ? mLastGpsAccuracyMeters : Float.NaN;
            mInactivityLastGpsSampleElapsedMs = useGps ? mLastGpsFixElapsedMs : -1;
            // Give one fresh grace period on acquisition/loss, not on each
            // stationary heartbeat or trigger pull while quality stays good.
            resetInactivityDelay(now);
        }
        return useGps;
    }

    private void updateStationaryGpsTracking(long now) {
        mStationaryGpsTracker.observe(hasReliableInactivityGps(now), mLastGpsLongitude,
                mLastGpsLatitude, mLastGpsAccuracyMeters, mLastGpsFixElapsedMs, now);
    }

    private void resetInactivityDelay(long now) {
        mNextInactivityReminderAt = now + INACTIVITY_FIRST_REMINDER_MS;
        scheduleInactivityVoiceReminder(INACTIVITY_FIRST_REMINDER_MS);
    }

    private void recordPlayerActivity() {
        if (!mInactivityReminderActive
                || Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING)
            return;
        long now = SystemClock.elapsedRealtime();
        if (refreshInactivityGpsMode(now))
            return;
        resetInactivityDelay(now);
    }

    private void recordGpsPlayerActivity(double longitude, double latitude) {
        if (!mInactivityReminderActive
                || Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING)
            return;
        long now = SystemClock.elapsedRealtime();
        updateStationaryGpsTracking(now);
        boolean useGps = refreshInactivityGpsMode(now);
        if (useGps) {
            // A cached heartbeat is not another movement sample. Keep the
            // anchor fixed so repeated small GPS jitters do not accumulate.
            if (mLastGpsFixElapsedMs <= mInactivityLastGpsSampleElapsedMs)
                return;
            mInactivityLastGpsSampleElapsedMs = mLastGpsFixElapsedMs;
        }
        if (!Globals.isValidCoordinates(mInactivityGpsLongitude, mInactivityGpsLatitude)) {
            mInactivityGpsLongitude = longitude;
            mInactivityGpsLatitude = latitude;
            mInactivityGpsAccuracyMeters = useGps ? mLastGpsAccuracyMeters : Float.NaN;
            return;
        }
        float[] distance = new float[1];
        Location.distanceBetween(mInactivityGpsLatitude, mInactivityGpsLongitude,
                latitude, longitude, distance);
        float threshold = useGps
                ? InactivityGpsPolicy.movementThresholdMeters(mInactivityGpsAccuracyMeters,
                        mLastGpsAccuracyMeters)
                : INACTIVITY_GPS_MOVEMENT_METERS;
        if (distance[0] < threshold)
            return;
        mInactivityGpsLongitude = longitude;
        mInactivityGpsLatitude = latitude;
        mInactivityGpsAccuracyMeters = useGps ? mLastGpsAccuracyMeters : Float.NaN;
        resetInactivityDelay(now);
    }

    private void scheduleInactivityVoiceReminder(long delayMillis) {
        if (!shouldAnnounceInactivityReminder())
            return;
        mCombatFeedbackHandler.removeCallbacks(mInactivityVoiceReminder);
        mCombatFeedbackHandler.postDelayed(mInactivityVoiceReminder, Math.max(0, delayMillis));
    }

    private void stopInactivityVoiceReminder() {
        mInactivityReminderActive = false;
        mCombatFeedbackHandler.removeCallbacks(mInactivityVoiceReminder);
        mInactivityGpsLatitude = Double.NaN;
        mInactivityGpsLongitude = Double.NaN;
        mInactivityUsesGps = false;
        mInactivityGpsAccuracyMeters = Float.NaN;
        mInactivityLastGpsSampleElapsedMs = -1;
        mStationaryGpsTracker.reset();
    }

    private void announceInactivityReminder() {
        // Reload and checkpoint instructions are time-sensitive; do not bury
        // either one beneath optional inactivity chatter.
        if (mReloadVoiceReminderActive || mRespawnQrVoiceReminderActive)
            return;
        if (mCountdownSpeech == null)
            initializeCountdownSpeech();
        TextToSpeech speech = mCountdownSpeech;
        if (!mCountdownSpeechReady || speech == null)
            return;
        try {
            speakGameText(speech, getString(mInactivityVoice.nextPrompt()), 1.0f, TextToSpeech.QUEUE_ADD,
                    INACTIVITY_REMINDER_UTTERANCE_ID, false);
        } catch (RuntimeException e) {
            Log.w(TAG, "Unable to speak inactivity reminder", e);
        }
    }

    /** Speak the confirmed-kill cue at 150% of the normal speech rate. */
    private void announceEnemyDestroyed() {
        speakRoundVoicePrompt(R.string.enemy_destroyed_voice_prompt);
    }

    private void playSound(int resId) {
        synchronized (mSoundLock) {
            SoundPool soundPool = mSoundPool;
            int soundID = mSoundIds.get(resId);
            // SoundPool loads asynchronously.  Skipping an effect during the first few
            // milliseconds of startup is preferable to allocating a MediaPlayer on a hot path.
            if (soundPool == null || soundID == 0 || !mLoadedSoundIds.get(soundID))
                return;
            // Keep release and play mutually exclusive: BLE callbacks may arrive while an
            // activity is closing, and a released native SoundPool is not safe to reuse.
            soundPool.play(soundID, 1.0f, 1.0f, 1, 0, 1.0f);
        }
    }

    private int getBatteryDrawableRes(GunBattery.Level level) {
        switch (level) {
            case HIGH: return R.drawable.ic_battery_full_green_24dp;
            case GOOD: return R.drawable.ic_battery_80_blue_24dp;
            case LOW: return R.drawable.ic_battery_50_yellow_24dp;
            case CRITICAL:
            case EMPTY: return R.drawable.ic_battery_alert_red_24dp;
            default: return R.drawable.ic_battery_unknown_24dp;
        }
    }

    private String batteryLabel(int label, GunBattery battery, boolean connected) {
        GunBattery.Level level = connected ? battery.level() : GunBattery.Level.UNKNOWN;
        int tenths = connected ? battery.voltageTenths() : GunBattery.VOLTAGE_UNKNOWN;
        boolean calibrated = tenths != GunBattery.VOLTAGE_UNKNOWN;
        int state;
        switch (level) {
            case HIGH: state = calibrated ? R.string.gun_battery_nimh_full
                    : R.string.gun_battery_high; break;
            case GOOD: state = R.string.gun_battery_good; break;
            case LOW: state = R.string.gun_battery_low; break;
            case CRITICAL: state = calibrated ? R.string.gun_battery_nimh_recharge
                    : R.string.gun_battery_critical; break;
            case EMPTY: state = R.string.gun_battery_nimh_empty; break;
            default: state = connected ? R.string.gun_battery_reading
                    : R.string.gun_battery_disconnected;
        }
        String condition = getString(state);
        if (calibrated) {
            String voltage = tenths == GunBattery.VOLTAGE_BELOW_RANGE
                    ? getString(R.string.gun_battery_voltage_below)
                    : tenths == GunBattery.VOLTAGE_ABOVE_RANGE
                    ? getString(R.string.gun_battery_voltage_above)
                    : getString(R.string.gun_battery_voltage, tenths / 10.0);
            condition = getString(R.string.gun_battery_voltage_state, voltage, condition);
        }
        if (connected && gunPowerMode(battery == mSecondGunBattery).isLowPower())
            condition = getString(R.string.gun_battery_low_power_state, condition);
        return getString(label, condition);
    }

    private void renderBatteryLabel(int viewId, int label, GunBattery battery,
                                    boolean connected) {
        TextView view = findViewById(viewId);
        if (view == null) return;
        String text = batteryLabel(label, battery, connected);
        if (android.text.TextUtils.equals(view.getText(), text)) return;
        GunBattery.Level level = connected ? battery.level() : GunBattery.Level.UNKNOWN;
        view.setText(text);
        view.setCompoundDrawablesWithIntrinsicBounds(getBatteryDrawableRes(level), 0, 0, 0);
        int color;
        switch (level) {
            case HIGH: color = 0xffbce698; break;
            case GOOD: color = 0xff8ccaff; break;
            case LOW: color = 0xffffba6a; break;
            case CRITICAL:
            case EMPTY: color = 0xffff7373; break;
            default: color = 0xffc6ccd3;
        }
        view.setTextColor(color);
    }

    private void updateBatteryDisplay() {
        GunBattery.Level level = mCommunicating ? mGunBattery.level() : GunBattery.Level.UNKNOWN;
        int drawableRes = getBatteryDrawableRes(level);
        if (mBatteryLevelIV != null && drawableRes != mBatteryDrawableRes) {
            mBatteryLevelIV.setImageResource(drawableRes);
            mBatteryDrawableRes = drawableRes;
        }
        if (mBatteryLevelIV != null)
            mBatteryLevelIV.setContentDescription(batteryLabel(R.string.gun_battery, mGunBattery, mCommunicating));
        boolean dual = isDualGunMode();
        renderBatteryLabel(R.id.lobby_gun_battery, dual ? R.string.gun_one_battery
                : R.string.gun_battery, mGunBattery, mCommunicating);
        View second = findViewById(R.id.lobby_second_gun_battery);
        if (second != null) second.setVisibility(dual ? View.VISIBLE : View.GONE);
        if (dual) renderBatteryLabel(R.id.lobby_second_gun_battery, R.string.gun_two_battery,
                mSecondGunBattery, mSecondaryCommunicating);
        mDisplayedBatteryLevels[0] = level;
        mDisplayedBatteryVoltages[0] = mCommunicating
                ? mGunBattery.voltageTenths() : GunBattery.VOLTAGE_UNKNOWN;
        mDisplayedBatteryLevels[1] = mSecondaryCommunicating
                ? mSecondGunBattery.level() : GunBattery.Level.UNKNOWN;
        mDisplayedBatteryVoltages[1] = mSecondaryCommunicating
                ? mSecondGunBattery.voltageTenths() : GunBattery.VOLTAGE_UNKNOWN;
        updateRecoilDisplay();
    }

    private void updateBatteryLevel(byte[] telemetry, boolean secondary) {
        GunBattery battery = secondary ? mSecondGunBattery : mGunBattery;
        battery.addSample(telemetry[RECOIL_OFFSET_BATTERY_LEVEL - 1],
                telemetry[RECOIL_OFFSET_BATTERY_LEVEL]);
        boolean powerChanged = updateGunPowerMode(secondary);
        int slot = secondary ? 1 : 0;
        boolean connected = secondary ? mSecondaryCommunicating : mCommunicating;
        GunBattery.Level level = connected ? battery.level() : GunBattery.Level.UNKNOWN;
        int voltage = connected ? battery.voltageTenths() : GunBattery.VOLTAGE_UNKNOWN;
        if (mRoundGunBatteries.observe(secondary ? mSecondaryDeviceAddress : mDeviceAddress,
                slot, battery.blasterType(), voltage)) saveRoundGunBatteries();
        // Compare with the rendered value: time expiry can change the estimate
        // before this packet arrives, even if adding the packet does not change it.
        // Do not relayout the lobby or allocate UI strings for every BLE notification.
        if (powerChanged || level != mDisplayedBatteryLevels[slot]
                || voltage != mDisplayedBatteryVoltages[slot])
            updateBatteryDisplay();
        // Opt-in, debug-only calibration capture. Never interpret raw units as volts here.
        // The launch extra works on older vendor phones that reject log.tag properties.
        if (BuildConfig.DEBUG && mBatteryDiagnosticsEnabled) {
            long now = SystemClock.elapsedRealtime();
            if (now - mBatteryDiagnosticAt[slot] >= 1_000) {
                mBatteryDiagnosticAt[slot] = now;
                GunBattery.Snapshot sample = battery.snapshot();
                Log.d("GunBattery", "ms=" + now + " slot=" + slot
                        + " address=" + (secondary ? mSecondaryDeviceAddress : mDeviceAddress)
                        + " type=" + sample.type + " samples=" + sample.count
                        + " latest=" + sample.latest + " mean=" + sample.mean
                        + " upperQuartileMean=" + sample.upperQuartileMean
                        + " min=" + sample.minimum + " max=" + sample.maximum
                        + " triggerHeld=" + isTriggerHeld(telemetry));
            }
        }
    }

    private void readGunDiagnosticIntent(Intent intent) {
        if (intent != null && intent.hasExtra("battery_diagnostics")) {
            mBatteryDiagnosticsEnabled = BuildConfig.DEBUG
                    && intent.getBooleanExtra("battery_diagnostics", false);
            if (BuildConfig.DEBUG)
                Log.i("GunBattery", "Capture " + (mBatteryDiagnosticsEnabled ? "enabled" : "disabled"));
        }
        if (intent != null && intent.hasExtra("fire_timing_diagnostics"))
            BluetoothLeService.setFireTimingCapture(
                    intent.getBooleanExtra("fire_timing_diagnostics", false));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        readGunDiagnosticIntent(intent);
    }

    private static int validatedHitSource(byte rawSource) {
        int source = rawSource & 0xff;
        int playerID = source >> 2;
        // Grenade packets use a special source byte, not a normal player ID.
        // Unsupported sources must not cause damage, consume lives, or earn points.
        return source == Globals.GRENADE_PLAYER_ID
                || (playerID > 0 && Globals.isValidPlayerID(playerID)) ? source : 0;
    }

    /**
     * Resolve a telemetry source to the player that should receive credit. Grenades use a
     * reserved source byte, so their owner has to come from the current pairing table instead
     * of the source's upper bits. An unpaired grenade remains a valid physical hit, but must not
     * be attributed to an out-of-range pseudo-player.
     */
    private byte resolveHitPlayerID(int hitSource, byte hitData) {
        if (hitSource != Globals.GRENADE_PLAYER_ID)
            return (byte) (hitSource >> 2);

        int grenadeID = (hitData & 0xF0) >> 4;
        if (grenadeID == 0)
            return 0;
        if (!Globals.isValidGrenadeID(grenadeID))
            return 0;

        Globals.getmGrenadePairingsSemaphore();
        try {
            int playerID = Globals.getInstance().mGrenadePairings[grenadeID];
            return playerID > 0 && Globals.isValidPlayerID(playerID) ? (byte) playerID : 0;
        } finally {
            Globals.getInstance().mGrenadePairingsSemaphore.release();
        }
    }

    private boolean isFriendlyHit(byte playerID) {
        return playerID > 0 && Globals.getInstance().mGameMode != Globals.GAME_MODE_FFA
                && Globals.getInstance().calcNetworkTeam(playerID) == mNetworkTeam;
    }

    private boolean isBenchedHit(byte playerID) {
        LobbyPlayer player = Globals.getInstance().mLobbyPlayers.get(playerID);
        return mUseNetwork && player != null && player.benched;
    }

    private boolean isDamageHit(int hitSource, byte hitData) {
        return hitSource != 0 && (hitSource != Globals.GRENADE_PLAYER_ID
                || (hitData & 0x0F) == GRENADE_DAMAGE);
    }

    private void notifyAttackerAlreadyDead(byte attackerID) {
        int playerID = attackerID & 0xff;
        Globals globals = Globals.getInstance();
        if (!mUseNetwork || playerID <= 0 || !Globals.isValidPlayerID(playerID)
                || playerID == globals.mPlayerID || isFriendlyHit(attackerID))
            return;
        long now = SystemClock.elapsedRealtime();
        if (mLastAlreadyDeadFeedbackAt[playerID] != 0
                && now - mLastAlreadyDeadFeedbackAt[playerID] < HIT_ANIMATION_DURATION_MILLISECONDS)
            return;
        mLastAlreadyDeadFeedbackAt[playerID] = now;
        sendUDPMessage(NetMsg.NETMSG_ALREADYDEAD, attackerID);
    }

    private void receiveGunTelemetry(Intent intent, boolean secondary) {
        long life = intent.getLongExtra(BluetoothLeService.EXTRA_TELEMETRY_LIFE,
                BluetoothLeService.telemetryLife());
        long receivedAt = intent.getLongExtra(BluetoothLeService.EXTRA_TELEMETRY_AT,
                SystemClock.elapsedRealtime());
        processTelemetryData(intent.getByteArrayExtra(BluetoothLeService.EXTRA_DATA), secondary, life, receivedAt);
    }

    // A gun can already be firing while Android is still delivering the refill
    // write completion. Its command echo confirms which magazine to compare.
    private boolean firedBeforeRefillCompletion(boolean secondary, int header, int ammo) {
        if ((secondary ? mSecondaryReloading : mReloading) != RELOADING_STATE_FINISHING)
            return false;
        byte[] pending = secondary ? mSecondaryPendingReloadCommand : mPendingReloadCommand;
        return pending != null && pending.length > 6 && pending[2] == 0x04
                && (pending[0] & 0xf0) == (header & 0xf0) && ammo < (pending[6] & 255);
    }

    /* Telemetry data is 20 bytes of raw data in the following format:
       00 upper nibble echoes the last command ID, lower nibble counts notifications modulo 16
       01 player ID, 01, 02, 03, etc. 00 when not set
       02 first byte is the power button 0 unpressed and 1 for pressed, second is button presses, 01 for trigger, 02 for reload, 04 for back button, add them together for pressing multiple buttons, so 07 means all three buttons are being pressed
       03 counters for the number of times a button has been pressed, the first byte is reload presses, second byte is trigger presses
       04 again a button counter, first byte is unused, second byte is for back/thumb/voice button presses
       05 first byte unused, second byte is a count of power button presses
       06 battery reading, low byte (raw units, not a percentage or calibrated volts)
       07 battery reading, high byte - 10 hex for fresh pistol alkalines, 0E for charged rechargeables; rifle values are about 50% higher; drops under recoil load
       08 hit 1: low three bits are the shot counter, grenades use the full byte
       09 hit by player ID 1, player 1 seems to be 0x04 and player 2 is 0x08, 0x0C, 0x10, 0x14, 0x18
       10 upper nibble is hit sensors for ID 1: 8 external, 4 front/center, 2 left, 1 right; lower nibble is a hit counter
       11 hit 2: low three bits are the shot counter, grenades use the full byte
       12 hit by player ID 2, player 1 seems to be 0x04 and player 2 is 0x08, sometimes this is the same as ID 1 but sometimes different if being shot by 2 people at once
       13 upper nibble is hit sensors for ID 2: 8 external, 4 front/center, 2 left, 1 right; lower nibble is a hit counter
       14 how many shots you have left, starts out at 0x1e which would be 30 in decimal and decreases when you pull the trigger
       15 flags: bit 0 is reload mode (clip out), bit 1 means external sensor disconnected
       16 starts as 02 but changes to 00 after player ID is set
       17 00 Unused?
       18 00 Unused?
       19 00 Unused?
     */
    private void processTelemetryData(final byte[] data) {
        processTelemetryData(data, false);
    }

    private void processTelemetryData(final byte[] data, boolean secondary) {
        processTelemetryData(data, secondary, BluetoothLeService.telemetryLife());
    }

    private void processTelemetryData(final byte[] data, boolean secondary, long life) {
        processTelemetryData(data, secondary, life, SystemClock.elapsedRealtime());
    }

    private void processTelemetryData(final byte[] data, boolean secondary, long life, long receivedAt) {
        if (secondary ? mSecondaryTelemetryCharacteristic == null
                : mTelemetryCharacteristic == null)
            return;
        if (data != null && data.length > RECOIL_OFFSET_SHOTS_REMAINING) {
            long currentLife = BluetoothLeService.telemetryLife();
            int gun = secondary ? 1 : 0;
            boolean stale = life != currentLife;
            if (stale && (life != currentLife - 1 || mLastGunTelemetryLife[gun] == currentLife))
                return;
            final boolean firstGunTelemetry = secondary ? !mSecondaryCommunicating : !mCommunicating;
            final int previousMagazine = (secondary ? mSecondaryLastShotCount : mLastShotCount) & 255;
            final boolean countRoundShots = Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING
                    && !mStartGameTimer && !roundEndReportPending() && !firstGunTelemetry
                    && (secondary ? mSecondaryReloading : mReloading) == RELOADING_STATE_NONE
                    && mPowerupUntil[Powerups.EMP] == 0;
            if (!stale && !secondary && mTriggerPairingActive) {
                // This is a level bit, so holding the trigger before this GATT
                // connection finishes is still detected; a counter-only test
                // could miss that first press.
                mConnectionTest = true;
                if (isTriggerHeld(data))
                    completeTriggerWeaponPairing(data);
                return;
            }
            byte player_id = data[RECOIL_OFFSET_TEAM];
            byte shotsRemaining = data[RECOIL_OFFSET_SHOTS_REMAINING];
            boolean clipOut = data.length > RECOIL_OFFSET_STATUS && (data[RECOIL_OFFSET_STATUS] & 1) != 0;
            //int buttons = data[RECOIL_OFFSET_BUTTONS];
            int receivedHitBy1 = validatedHitSource(data[RECOIL_OFFSET_HIT_BY1]);
            // Often, hit_by_player2 is the same player ID as player1
            int receivedHitBy2 = validatedHitSource(data[RECOIL_OFFSET_HIT_BY2]);
            byte receivedShot1 = (byte) (data[RECOIL_OFFSET_HIT_BY1_SHOTID]
                    & (receivedHitBy1 == Globals.GRENADE_PLAYER_ID ? 0xff : 0x07));
            byte receivedShot2 = (byte) (data[RECOIL_OFFSET_HIT_BY2_SHOTID]
                    & (receivedHitBy2 == Globals.GRENADE_PLAYER_ID ? 0xff : 0x07));
            long seenAt = SystemClock.elapsedRealtime();
            // Save raw slots even when the other blaster already counted a hit.
            // Queued previous-life packets can only prime this gun's history
            // before its first current-life packet.
            int repeats = mGunHitHistory[gun].observe(data[0],
                    receivedHitBy1, receivedShot1, data[RECOIL_OFFSET_HIT_BY1_SENSOR],
                    receivedHitBy2, receivedShot2, data[RECOIL_OFFSET_HIT_BY2_SENSOR],
                    seenAt, stale);
            if (stale) return;
            mLastGunTelemetryLife[gun] = life;
            // Grenade pairing and disarm still see all control reports.
            int hit_by_player1 = receivedHitBy1;
            int hit_by_player2 = receivedHitBy2;
            if ((repeats & GunHitHistory.REPEAT_FIRST) != 0 && isDamageHit(receivedHitBy1, receivedShot1))
                hit_by_player1 = 0;
            if ((repeats & GunHitHistory.REPEAT_SECOND) != 0 && isDamageHit(receivedHitBy2, receivedShot2))
                hit_by_player2 = 0;
            // Both sensors can see the same physical shot. Remove cached
            // records first so a fresh reuse in either slot still counts.
            if (hit_by_player2 == hit_by_player1 && receivedShot2 == receivedShot1)
                hit_by_player2 = 0;
            // Remember primary hits before gun 2's first packet, too. That
            // first packet must not count the same physical hit a second time.
            if (isLocalBoss()) {
                int source1 = hit_by_player1 == Globals.GRENADE_PLAYER_ID
                        ? 33 : hit_by_player1 >> 2;
                int source2 = hit_by_player2 == Globals.GRENADE_PLAYER_ID
                        ? 33 : hit_by_player2 >> 2;
                if (!mDualGunHitDeduper.accept(gun, source1, receivedShot1 & 0xff,
                        data[RECOIL_OFFSET_HIT_BY1_SENSOR], seenAt))
                    hit_by_player1 = 0;
                if (!mDualGunHitDeduper.accept(gun, source2, receivedShot2 & 0xff,
                        data[RECOIL_OFFSET_HIT_BY2_SENSOR], seenAt))
                    hit_by_player2 = 0;
            }
            byte trigger_counter = (byte)(data[RECOIL_OFFSET_RELOAD_TRIGGER_COUNTER] & (byte)0x0F);
            byte reload_counter = (byte)(data[RECOIL_OFFSET_RELOAD_TRIGGER_COUNTER] & (byte)0xF0);
            byte thumb_counter = data[RECOIL_OFFSET_THUMB_COUNTER];
            // Byte 5 packs two independent counters: power in the low nibble,
            // recoil cycles in the high nibble. Recoil feedback is not a power
            // button press and must not toggle recoil or enqueue more settings.
            byte power_counter = (byte) (data[RECOIL_OFFSET_POWER_COUNTER] & 0x0f);
            if (!secondary)
                mConnectionTest = true;
            if (secondary && !mSecondaryCommunicating) {
                mSecondaryCommunicating = true;
                mSecondaryLastTriggerCount = trigger_counter;
                mSecondaryLastReloadButtonCount = reload_counter;
                mSecondaryLastThumbButtonCount = thumb_counter;
                mSecondaryLastPowerButtonCount = power_counter;
                mSecondaryLastShotCount = shotsRemaining;
                setSecondWeaponTeam();
                setShotMode(mCurrentShotMode);
                setRecoil(mRecoilEnabled);
                updateSecondGunControls();
            } else if (!secondary && !mCommunicating) {
                mCommunicating = true;
                cancelPrimaryReconnect();
                cancelWeaponSyncTriggerHint();
                RelativeLayout connectLayout = findViewById(R.id.connect_layout);
                if (connectLayout != null) connectLayout.setVisibility(View.GONE);
                RelativeLayout playLayout = findViewById(R.id.play_layout);
                if (playLayout != null) playLayout.setVisibility(View.VISIBLE);
                // Reset last counters when we start a new connection
                mLastTriggerCount = trigger_counter;
                mLastReloadButtonCount = reload_counter;
                mLastThumbButtonCount = thumb_counter;
                mLastPowerButtonCount = power_counter;
                setShotMode(mCurrentShotMode);
                if (Globals.getInstance().mPlayerID != 0)
                    setTeam();
                // Apply even a requested On: this gun may have a remembered low-power latch.
                setRecoil(mRecoilEnabled);
                updateSharedLobby();
                renderLobby();
                if (isLocalBoss() && !mSecondaryDeviceAddress.isEmpty())
                    setupSecondaryBLEServiceConnection();
                updateSecondGunControls();
            }
            // Count before hit handling can eliminate this player or a reload
            // button can change state in the same packet. Both guns contribute
            // actual magazine deltas, never trigger pulls or disabled zeros.
            int firedShots = previousMagazine - (shotsRemaining & 255);
            // End protection before evaluating either hit in this same packet.
            // Retain the cutoff for earlier callbacks queued on either gun.
            if (hasRespawnProtection(receivedAt) && !clipOut && !firstGunTelemetry
                    && mPowerupUntil[Powerups.EMP] == 0
                    && ((countRoundShots && firedShots > 0)
                        || firedBeforeRefillCompletion(secondary, data[0], shotsRemaining & 255)))
                mRespawnProtectionUntil = receivedAt;
            if (countRoundShots && !clipOut && firedShots > 0) {
                mRoundShots = (int) Math.min(Globals.MAX_SCOREBOARD_VALUE, (long) mRoundShots + firedShots);
                reportHostedShots(firedShots);
            }
            byte lastTriggerCount = secondary ? mSecondaryLastTriggerCount : mLastTriggerCount;
            if (trigger_counter != lastTriggerCount) {
                if (secondary)
                    mSecondaryLastTriggerCount = trigger_counter;
                else
                    mLastTriggerCount = trigger_counter;
                // Without reliable GPS, either boss gun counts as participation,
                // including an empty pull. Good GPS requires actual movement.
                recordPlayerActivity();
                if (!isInitialRoundCountdown() && (shotsRemaining == 0
                        || Globals.getInstance().mGameState != Globals.GAME_STATE_RUNNING)) {
                    playSound(R.raw.empty);
                    int emptyPulls = secondary ? ++mSecondaryEmptyTriggerCount : ++mEmptyTriggerCount;
                    if (emptyPulls >= MAX_EMPTY_TRIGGER_PULLS
                            && Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING) {
                        if (secondary)
                            startSecondaryReload(RELOADING_STATE_STARTED);
                        else
                            startReload(); // Auto reload after repeated empty trigger pulls.
                    }
                }
            }
            /* Rather than monitor if a button is currently pressed, we monitor the counter. Usually
               when the player presses a button, we see many packets showing that the button is
               pressed. We don't want to toggle recoil or modes with every packet we receive so it
               makes more sense to just monitor when the counter changes so we can toggle eactly
               once each time that button is pressed. */
            if (reload_counter != (secondary ? mSecondaryLastReloadButtonCount
                    : mLastReloadButtonCount)) {
                if (secondary)
                    mSecondaryLastReloadButtonCount = reload_counter;
                else
                    mLastReloadButtonCount = reload_counter;
                if (!isInitialRoundCountdown() && (shotsRemaining & 255) != activeMagazineSize()) {
                    if (secondary)
                        startSecondaryReload(RELOADING_STATE_STARTED);
                    else
                        startReload();
                }
            }
            if (thumb_counter != (secondary ? mSecondaryLastThumbButtonCount : mLastThumbButtonCount)) {
                if (secondary)
                    mSecondaryLastThumbButtonCount = thumb_counter;
                else
                    mLastThumbButtonCount = thumb_counter;
                if (mCurrentShotMode == Globals.SHOT_MODE_SINGLE) {
                    if (Globals.getInstance().mAllowBurst3ShotMode)
                        setShotMode(Globals.SHOT_MODE_BURST);
                    else if (Globals.getInstance().mAllowAutoShotMode)
                        setShotMode(Globals.SHOT_MODE_FULL_AUTO);
                    else
                        setShotMode(Globals.SHOT_MODE_SINGLE);
                } else if (mCurrentShotMode == Globals.SHOT_MODE_BURST) {
                    if (Globals.getInstance().mAllowAutoShotMode)
                        setShotMode(Globals.SHOT_MODE_FULL_AUTO);
                    else if (Globals.getInstance().mAllowSingleShotMode)
                        setShotMode(Globals.SHOT_MODE_SINGLE);
                    else
                        setShotMode(Globals.SHOT_MODE_BURST);
                } else if (mCurrentShotMode == Globals.SHOT_MODE_FULL_AUTO) {
                    if (Globals.getInstance().mAllowSingleShotMode)
                        setShotMode(Globals.SHOT_MODE_SINGLE);
                    else if (Globals.getInstance().mAllowBurst3ShotMode)
                        setShotMode(Globals.SHOT_MODE_BURST);
                    else
                        setShotMode(Globals.SHOT_MODE_FULL_AUTO);
                }
            }
            if (power_counter != (secondary ? mSecondaryLastPowerButtonCount : mLastPowerButtonCount)) {
                if (secondary)
                    mSecondaryLastPowerButtonCount = power_counter;
                else
                    mLastPowerButtonCount = power_counter;
                if (Globals.getInstance().mTournamentMode) {
                    // Ignore an otherwise valid local recoil toggle while the ruleset is active.
                    setRecoil(true);
                } else {
                    mRecoilEnabled = !mRecoilEnabled;
                    setRecoil(mRecoilEnabled);
                }
            }
            updateBatteryLevel(data, secondary);
            /*if (buttons != 0) {
                boolean trigger = false;
                boolean reload = false;
                boolean thumb = false;
                boolean power = false;
                if ((buttons & RECOIL_TRIGGER_BIT) != 0) trigger = true;
                if ((buttons & RECOIL_RELOAD_BIT) != 0) reload = true;
                if ((buttons & RECOIL_THUMB_BIT) != 0) thumb = true;
                if ((buttons & RECOIL_POWER_BIT) != 0) power = true;
                //Log.d(TAG, "trigger: " + (trigger ? "X" : " ") + " reload: " + (reload ? "X" : " ") + " thumb: " + (thumb ? "X" : " ") + " power: " + (power ? "X" : " "));
                if (power) {
                    mHitsTaken = 0;
                    mHitsTakenTV.setText("0");
                }
            }*/
            if (hit_by_player1 != 0 || hit_by_player2 != 0) {
                int healthRemoved = 0;
                int incomingHitSensorMask = 0;
                byte hit_by_id = 0;
                if (hit_by_player1 == Globals.GRENADE_PLAYER_ID)
                    processGrenadeCommand(data[RECOIL_OFFSET_HIT_BY1_SHOTID]);
                if (hit_by_player2 == Globals.GRENADE_PLAYER_ID)
                    processGrenadeCommand(data[RECOIL_OFFSET_HIT_BY2_SHOTID]);
                byte hitByPlayer1ID = resolveHitPlayerID(hit_by_player1,
                        data[RECOIL_OFFSET_HIT_BY1_SHOTID]);
                byte hitByPlayer2ID = resolveHitPlayerID(hit_by_player2,
                        data[RECOIL_OFFSET_HIT_BY2_SHOTID]);
                // Capture this before processing the packet. A hit that causes
                // elimination remains a normal HIT/OUT result; only a shot at
                // someone who was already down gets the ALREADY DEAD response.
                final boolean playerWasAlreadyEliminated = Globals.getInstance().mGameState
                        == Globals.GAME_STATE_ELIMINATED;
                // The hit histories above still consume protected events. Do
                // not report hits, score, vibrate or drain shields for them.
                if (!hasRespawnProtection(receivedAt) && !roundEndReportPending()
                        && Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) {
                    if (hit_by_player1 != 0 && (hit_by_player1 == Globals.GRENADE_PLAYER_ID
                            || !isBenchedHit(hitByPlayer1ID))) {
                        if (playerWasAlreadyEliminated) {
                            if (!mStartGameTimer && isDamageHit(hit_by_player1,
                                    data[RECOIL_OFFSET_HIT_BY1_SHOTID]))
                                notifyAttackerAlreadyDead(hitByPlayer1ID);
                        } else if (hit_by_player1 == Globals.GRENADE_PLAYER_ID && (data[RECOIL_OFFSET_HIT_BY1_SHOTID] & 0x0F) != GRENADE_DAMAGE) {
                            // Ignore non-damage events from grenades
                        } else {
                            mHitsTaken = incrementCounter(mHitsTaken, Globals.MAX_SCOREBOARD_VALUE);
                            String hitsTaken = "" + mHitsTaken;
                            mHitsTakenTV.setText(hitsTaken);
                            // Offline games have no per-player settings snapshot. Use the
                            // locally configured damage value instead of silently reverting
                            // every weapon to the one-hit default.
                            healthRemoved = hit_by_player1 == Globals.GRENADE_PLAYER_ID
                                    ? Globals.getInstance().mGrenadeDamage
                                    : Globals.getInstance().mDamage;
                            if (mUseNetwork) {
                                if (hit_by_player1 != Globals.GRENADE_PLAYER_ID
                                        && isFriendlyHit(hitByPlayer1ID)) {
                                    //Log.d(TAG, "friendly fire ignored");
                                    healthRemoved = 0;
                                } else {
                                    if (hit_by_player1 != Globals.GRENADE_PLAYER_ID)
                                        healthRemoved = getPlayerDamage(hitByPlayer1ID);
                                    hit_by_id = hitByPlayer1ID;
                                    reportHostedHit(hit_by_player1,
                                            data[RECOIL_OFFSET_HIT_BY1_SHOTID], hitByPlayer1ID);
                                    if (hitByPlayer1ID > 0 && mLastHitMessage < System.currentTimeMillis()) {
                                        mLastHitMessage = System.currentTimeMillis() + HIT_ANIMATION_DURATION_MILLISECONDS;
                                if (survivesDamage(healthRemoved))
                                            sendUDPMessage(NetMsg.NETMSG_HIT, hitByPlayer1ID);
                                        else
                                            sendUDPMessage(NetMsg.NETMSG_OUT, hitByPlayer1ID);
                                    }
                                }
                            }
                            if (healthRemoved != 0)
                                incomingHitSensorMask |= hitSensorMask(
                                        data[RECOIL_OFFSET_HIT_BY1_SENSOR]);
                        }
                    }
                    if (hit_by_player2 != 0
                            && (hit_by_player2 == Globals.GRENADE_PLAYER_ID
                            || !isBenchedHit(hitByPlayer2ID))
                            && (playerWasAlreadyEliminated || survivesDamage(healthRemoved))) {
                        if (playerWasAlreadyEliminated) {
                            if (!mStartGameTimer && isDamageHit(hit_by_player2,
                                    data[RECOIL_OFFSET_HIT_BY2_SHOTID]))
                                notifyAttackerAlreadyDead(hitByPlayer2ID);
                        } else if (hit_by_player2 == Globals.GRENADE_PLAYER_ID && (data[RECOIL_OFFSET_HIT_BY2_SHOTID] & 0x0F) != GRENADE_DAMAGE) {
                            // Ignore non-damage events from grenades
                        } else {
                            mHitsTaken = incrementCounter(mHitsTaken, Globals.MAX_SCOREBOARD_VALUE);
                            mHitsTakenTV.setText(String.valueOf(mHitsTaken));
                            int secondHitDamage = hit_by_player2 == Globals.GRENADE_PLAYER_ID
                                    ? Globals.getInstance().mGrenadeDamage
                                    : Globals.getInstance().mDamage;
                            if (mUseNetwork) {
                                if (hit_by_player2 != Globals.GRENADE_PLAYER_ID
                                        && isFriendlyHit(hitByPlayer2ID)) {
                                    //Log.d(TAG, "friendly fire ignored");
                                    secondHitDamage = 0;
                                } else {
                                    if (hit_by_player2 != Globals.GRENADE_PLAYER_ID)
                                        secondHitDamage = getPlayerDamage(hitByPlayer2ID);
                                    hit_by_id = hitByPlayer2ID;
                                    reportHostedHit(hit_by_player2,
                                            data[RECOIL_OFFSET_HIT_BY2_SHOTID], hitByPlayer2ID);
                                    if (hitByPlayer2ID > 0 && mLastHitMessage < System.currentTimeMillis()) {
                                        mLastHitMessage = System.currentTimeMillis() + HIT_ANIMATION_DURATION_MILLISECONDS;
                                        if (survivesDamage(healthRemoved + secondHitDamage))
                                            sendUDPMessage(NetMsg.NETMSG_HIT, hitByPlayer2ID);
                                        else
                                            sendUDPMessage(NetMsg.NETMSG_OUT, hitByPlayer2ID);
                                    }
                                }
                            }
                            if (secondHitDamage != 0)
                                incomingHitSensorMask |= hitSensorMask(
                                        data[RECOIL_OFFSET_HIT_BY2_SENSOR]);
                            healthRemoved += secondHitDamage;
                        }
                    }
                    if (healthRemoved != 0) {
                        if (Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING) {
                            if (isOriginalZombieProtected() && !hasPowerup(Powerups.INVULNERABLE)) {
                                drainOriginalZombieAmmo(Math.max(1, -healthRemoved));
                                showIncomingHitFeedback(hit_by_id, incomingHitSensorMask);
                            } else {
                                takeDamage(healthRemoved);
                            if (mHealth > 0) {
                                showIncomingHitFeedback(hit_by_id, incomingHitSensorMask);
                            } else {
                                handlePlayerElimination(hit_by_id);
                            }
                            }
                        }
                    }
                }
            }
            // Before joining, the gun can supply a local player selection.
            // Once joined, its telemetry only confirms the host's assigned ID.
            // Zero is an unconfigured/reset blaster, not a new player selection.
            // Invalid status bytes must not become reload or network identities.
            handleReportedGunPlayerID(player_id, secondary);
            /* We monitor the last shot count rather than trigger pulls here so we know when to
               update the displayed shots remaining and play shooting sounds. pew! pew! */
            // A pre-refill clip-out sample can arrive just after write success.
            // Keep the loaded baseline for the first live magazine delta.
            if (!(clipOut && countRoundShots)
                    && (secondary ? mSecondaryLastShotCount : mLastShotCount) != shotsRemaining) {
                if (secondary) {
                    mSecondaryLastShotCount = shotsRemaining;
                    updateSecondGunControls();
                    publishPeerRuntimeState();
                } else {
                    setShotsRemaining(shotsRemaining);
                }
                int reloadState = secondary ? mSecondaryReloading : mReloading;
                if ((shotsRemaining & 255) != activeMagazineSize()
                        && reloadState == RELOADING_STATE_NONE
                        && Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING
                        && !mStartGameTimer
                        // The deadline may pass before the expiry tick restores saved ammo.
                        && mPowerupUntil[Powerups.EMP] == 0) {
                    playSound(R.raw.shootingshort);
                    if (mUseNetwork && mLastShotFired < System.currentTimeMillis()) {
                        mLastShotFired = System.currentTimeMillis() + HIT_ANIMATION_DURATION_MILLISECONDS;
                        sendUDPMessageAll(NetMsg.NETMSG_SHOTFIRED);
                    }
                    if (Globals.getInstance().mReloadOnEmpty && shotsRemaining == 0
                            && Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) {
                        if (secondary)
                            startSecondaryReload(RELOADING_STATE_STARTED);
                        else
                            startReload();
                    }
                }
            }
            // Handy utility code if you want to see the raw data
            /*if (data != null && data.length > 0) {
                final StringBuilder stringBuilder = new StringBuilder(data.length);
                for(byte byteChar : data)
                    stringBuilder.append(String.format("%02X ", byteChar));
                Log.d(TAG, stringBuilder.toString());
            }*/
        } else if (data != null) {
            Log.w(TAG, "Ignoring short telemetry packet: " + data.length + " bytes");
        }
    }

    private void processGrenadeCommand(byte data) {
        int command = data & 0x0F;
        byte grenadeID = (byte) ((data & 0xF0) >> 4);
        Globals globals = Globals.getInstance();
        if (command == GRENADE_PAIR_ID) {
            if (grenadeID == 0)
                return;
            clearGrenadePairingSignal();
            clearPendingGrenadePairing();
            mPendingGrenadeID = grenadeID;
            mGrenadeConfirmTimeout = () -> {
                mGrenadeConfirmTimeout = null;
                mPendingGrenadeID = 0;
                updateGrenadePairingDisplay();
            };
            mWeaponPairingHandler.postDelayed(mGrenadeConfirmTimeout, 30_000L);
            updateGrenadePairingDisplay();
            return;
        } else if (command == GRENADE_NEW_PAIR) {
            clearPendingGrenadePairing();
            noteGrenadePairingSignal();
            if (grenadeID != 0 && grenadeID == globals.mPairedGrenadeID) {
                globals.mPairedGrenadeID = 0;
                updateGrenadePairingDisplay();
                publishGrenadePairing();
            }
            return;
        } else if (command == GRENADE_DISARM && grenadeID != 0
                && (grenadeID == globals.mPairedGrenadeID
                || grenadeID == mPendingGrenadeID)) {
            clearPendingGrenadePairing();
            if (grenadeID != globals.mPairedGrenadeID) {
                updateGrenadePairingDisplay();
                return;
            }
            clearGrenadePairingSignal();
            globals.mPairedGrenadeID = 0;
        } else {
            return;
        }
        updateGrenadePairingDisplay();
        publishGrenadePairing();
    }

    private void noteGrenadePairingSignal() {
        mGrenadePairingInProgress = true;
        if (mGrenadePairingTimeout != null)
            mWeaponPairingHandler.removeCallbacks(mGrenadePairingTimeout);
        mGrenadePairingTimeout = () -> {
            mGrenadePairingTimeout = null;
            mGrenadePairingInProgress = false;
            updateGrenadePairingDisplay();
        };
        mWeaponPairingHandler.postDelayed(mGrenadePairingTimeout, 3_000L);
        updateGrenadePairingDisplay();
    }

    private void clearGrenadePairingSignal() {
        if (mGrenadePairingTimeout != null) {
            mWeaponPairingHandler.removeCallbacks(mGrenadePairingTimeout);
            mGrenadePairingTimeout = null;
        }
        mGrenadePairingInProgress = false;
    }

    private final BroadcastReceiver mUDPUpdateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!mNetworkReceiverRegistered || isFinishing() || isDestroyed() || intent == null)
                return;
            if (intent.hasExtra(TcpClient.EXTRA_START_EVENT_ID)) {
                if (mTcpClient == null || !mUseNetwork || !mReady || !networkServicesReady())
                    return;
                intent = mTcpClient.consumePendingGameStart(intent.getLongExtra(TcpClient.EXTRA_START_EVENT_ID, 0));
                if (intent == null)
                    return;
            }
            final boolean tcpTerminal = intent.hasExtra(TcpClient.EXTRA_TERMINAL_EVENT_ID);
            if (tcpTerminal) {
                long eventId = intent.getLongExtra(TcpClient.EXTRA_TERMINAL_EVENT_ID, 0);
                if (mTcpClient == null || eventId <= 0)
                    return;
                intent = mTcpClient.consumePendingTerminalEvent(eventId);
                if (intent == null)
                    return; // Already handled, or belongs to an earlier session/service.
            }
            final String action = intent.getAction();
            if (shouldIgnoreStaleDiscoveryFailure(intent, tcpTerminal))
                return;
            if (mAppUpdates != null && (NetMsg.NETMSG_LISTPLAYERS.equals(action)
                    || NetMsg.NETMSG_NETWORKCONNECTED.equals(action) || NetMsg.NETMSG_NETWORKDISCONNECTED.equals(action)
                    || NetMsg.NETMSG_PEERHOSTCHANGED.equals(action) || NetMsg.NETMSG_PLAYERTRANSFERRED.equals(action)
                    || NetMsg.NETMSG_STARTGAME.equals(action) || NetMsg.NETMSG_ENDGAME.equals(action)
                    || NetMsg.NETMSG_ROUNDCOMPLETE.equals(action) || NetMsg.NETMSG_HOSTTAKEOVER.equals(action)
                    || NetMsg.NETMSG_SERVERCANCEL.equals(action) || NetMsg.NETMSG_SERVERUNREACHABLE.equals(action)
                    || NetMsg.NETMSG_VERSIONERROR.equals(action) || NetMsg.NETMSG_FAILEDTOJOIN.equals(action)
                    || NetMsg.NETMSG_QRJOINREJECTED.equals(action))) mAppUpdates.onSourceChanged();
            final boolean tcpRoundEnd = intent.getBooleanExtra(TcpClient.EXTRA_ROUND_END, false);
            if ((tcpTerminal || tcpRoundEnd) && !mIsServer && (NetMsg.NETMSG_ENDGAME.equals(action)
                    || NetMsg.NETMSG_SERVERCANCEL.equals(action) || NetMsg.NETMSG_VERSIONERROR.equals(action)))
                mClientRoundEndDelivered = true;
            if (NetMsg.NETMSG_POWERUP.equals(action)) {
                receivePowerup(intent);
                return;
            }
            if (NetMsg.NETMSG_ROUNDCOMPLETE.equals(action)) {
                if (!mUseNetwork) return;
                String token = intent.getStringExtra(NetMsg.INTENT_ROUND_TOKEN);
                if (token == null) return;
                if (token.equals(mActivePeerRoundToken)) {
                    releaseMatch();
                    endGame();
                } else if (mMatchSession.complete(token)) {
                    saveMatchSession();
                    clearRoundSitOut();
                    mLobbyNotice = null;
                    renderLobby();
                } else if (Globals.getInstance().mGameState == Globals.GAME_STATE_NONE
                        && token.equals(Globals.getInstance().mSittingOutRoundToken)) {
                    clearRoundSitOut();
                    mSharedLobby.clear();
                    mLobbyNotice = null;
                    if (!mIsServer) {
                        mReady = false;
                        setReady(false);
                    }
                    renderLobby();
                }
                return;
            }
            if (NetMsg.NETMSG_GPSLOCUPDATE.equals(action)) {
                receiveLocalGpsLocation(intent);
                return;
            }
            if (NetMsg.NETMSG_GPSSETTING.equals(action)) {
                updateGpsCoordinatesDisplay();
                return;
            }
            if (NetMsg.NETMSG_ENDVOTE.equals(action) || NetMsg.NETMSG_PEERHOSTCHANGED.equals(action)) {
                String token = intent.getStringExtra(NetMsg.INTENT_ROUND_TOKEN);
                if (!mUseNetwork || token == null || !token.equals(mActivePeerRoundToken)
                        || Globals.getInstance().mGameState == Globals.GAME_STATE_NONE) return;
                if (NetMsg.NETMSG_PEERHOSTCHANGED.equals(action) && mUDPListenerService != null) {
                    mIsServer = mUDPListenerService.isPeerStateAuthority();
                    if (Globals.getInstance().mServerIP != null && mMatchSession.handoff(
                            Globals.getInstance().mServerIP.getHostAddress(), token)) saveMatchSession();
                    if (mIsServer && mTcpServer != null) {
                        JSONObject inheritedPowerups = mTcpClient == null ? null : mTcpClient.powerupAuthoritySnapshot();
                        if (mTcpClient != null) mTcpClient.stopTcpClient();
                        mTcpServer.resumePeerRound(mSynchronizedRoundID, mSynchronizedStartAt,
                                mSynchronizedEndAt, mActivePeerRoundToken);
                        mTcpServer.restorePowerupAuthority(inheritedPowerups);
                    } else if (mTcpClient != null) {
                        mTcpClient.restartAfterHostTakeover();
                    }
                } else
                    showEndGameVoteRequest();
                return;
            }
            if (NetMsg.NETMSG_LOBBYWAIT.equals(action)) {
                if (!mUseNetwork || mIsServer) return;
                rememberMatch(Globals.getInstance().mServerIP,
                        intent.getStringExtra(NetMsg.INTENT_ROUND_TOKEN));
                Globals.getInstance().mLocalLobbyBenched = true;
                Globals.getInstance().mWaitingForLobbyRoundEnd = true;
                Globals.getInstance().mLobbyRoundActive = true;
                mLobbyNotice = getString(R.string.lobby_playing_elsewhere);
                if (Globals.getInstance().mServerIP != null) {
                    long now = SystemClock.elapsedRealtime();
                    SharedLobby.Host host = mTcpClient == null ? null : mTcpClient.lobbyHost(now);
                    if (host == null) host = mSharedLobby.get(Globals.getInstance().mServerIP, now);
                    mSharedLobby.observe(new SharedLobby.Host(Globals.getInstance().mServerIP,
                            host == null ? isDedicatedServerConnection()
                                    ? SharedLobby.Kind.DEDICATED_PHONE : SharedLobby.Kind.AUTO_PHONE : host.kind,
                            true, now, host == null ? 0 : now - host.startedAt));
                }
                if (mTcpClient != null && !mTcpClient.isDedicatedServer()) {
                    mTcpClient.stopTcpClient();
                    mReady = false;
                    mLobbyJoined = false;
                    startGameInviteListening();
                }
                renderLobby();
                return;
            }
            if (NetMsg.NETMSG_SHAREDLOBBY.equals(action)) {
                try {
                    String address = intent.getStringExtra(UDPListenerService.INTENT_SERVERIP);
                    String wireKind = intent.getStringExtra(NetMsg.INTENT_LOBBY_HOST_KIND);
                    SharedLobby.Kind kind = wireKind == null
                            ? intent.getBooleanExtra(NetMsg.INTENT_LOBBY_DEDICATED, false)
                            ? SharedLobby.Kind.DEDICATED_PHONE : SharedLobby.Kind.AUTO_PHONE
                            : SharedLobby.Kind.parse(wireKind);
                    if (address != null && kind != null) {
                        mSharedLobby.observe(new SharedLobby.Host(InetAddress.getByName(address),
                                kind,
                                intent.getBooleanExtra(NetMsg.INTENT_LOBBY_PLAYING, false),
                                SystemClock.elapsedRealtime(),
                                intent.getLongExtra(NetMsg.INTENT_LOBBY_HOST_AGE, 0)));
                        updateSharedLobby();
                        renderLobby();
                    }
                } catch (UnknownHostException ignored) { }
                return;
            }
            if (NetMsg.NETMSG_GAMEINVITE.equals(action)) {
                if (Globals.getInstance().mLocalLobbyBenched) return;
                showGameInvite(intent);
                return;
            }
            if (NetMsg.NETMSG_LOBBYINVITE.equals(action)) {
                joinNearbyLobby(intent);
                return;
            }
            if (NetMsg.NETMSG_HOSTTAKEOVER.equals(action)) {
                // Explicit laptop announcements still go through election and
                // expiry; they cannot interrupt a round or displace an older laptop.
                try {
                    String address = intent.getStringExtra(UDPListenerService.INTENT_SERVERIP);
                    if (address != null && mSharedLobby.get(InetAddress.getByName(address),
                            SystemClock.elapsedRealtime()) == null)
                        mSharedLobby.observe(new SharedLobby.Host(InetAddress.getByName(address),
                                SharedLobby.Kind.LAPTOP, false, SystemClock.elapsedRealtime(), 0));
                } catch (UnknownHostException ignored) { }
                updateSharedLobby();
                return;
            }
            if (NetMsg.NETMSG_STARTGAME.equals(action)
                    && intent.getBooleanExtra(NetMsg.INTENT_START_TIME_ADJUSTMENT, false)) {
                applySynchronizedStartAdjustment(intent);
                return;
            }
            if (isPeerRoundScopedAction(action) && intent.hasExtra(NetMsg.INTENT_ROUND_TOKEN)
                    && !isCurrentPeerRoundEvent(intent))
                return;
            if (!mUseNetwork && (NetMsg.NETMSG_ENDGAME.equals(action)
                    || NetMsg.NETMSG_SERVERCANCEL.equals(action) || NetMsg.NETMSG_VERSIONERROR.equals(action)
                    || NetMsg.NETMSG_SERVERUNREACHABLE.equals(action)))
                return;
            if (mLobbyTakeoverPending && (NetMsg.NETMSG_SERVERCANCEL.equals(action)
                    || NetMsg.NETMSG_SERVERUNREACHABLE.equals(action))) return;
            boolean gameplayEvent = NetMsg.NETMSG_SHOTFIRED.equals(action)
                    || NetMsg.NETMSG_HIT.equals(action) || NetMsg.NETMSG_OUT.equals(action)
                    || NetMsg.NETMSG_ALREADYDEAD.equals(action)
                    || NetMsg.NETMSG_ELIMINATED.equals(action)
                    || NetMsg.NETMSG_TEAMELIMINATED.equals(action)
                    || NetMsg.NETMSG_TEAMSCORESTATE.equals(action)
                    || NetMsg.NETMSG_CTFSTATE.equals(action)
                    || NetMsg.NETMSG_INFECTIONSTATE.equals(action);
            if (gameplayEvent && (!mUseNetwork || Globals.getInstance().mGameState == Globals.GAME_STATE_NONE))
                return; // Messages already in flight must not change a completed round.
            if (gameplayEvent && mStartGameTimer)
                return; // Initial countdown is not a scoring or firing phase.
            if (gameplayEvent && roundEndReportPending())
                return; // The host is delivering frozen reports, not another scoring phase.
            if (NetMsg.NETMSG_RESPAWNGRANTED.equals(action)) {
                // A dedicated host may grant either a checkpoint request or a
                // Game Master override.  Ignore late grants from an older life
                // or a finished round.
                if (isDedicatedServerConnection() && !mStartGameTimer
                        && Globals.getInstance().mGameState == Globals.GAME_STATE_ELIMINATED)
                    finishSpawn(false);
            } else if (NetMsg.NETMSG_SHOTFIRED.equals(action)) {
                // Play a sound?
                mLastShotFired = System.currentTimeMillis() + HIT_ANIMATION_DURATION_MILLISECONDS; // Keeps us from spamming shots fired messages
                if (mShotsFiredIV != null && mShotsFiredIV.getVisibility() != View.VISIBLE) {
                    // Show the "shots fired" image
                    mShotsFiredIV.setVisibility(View.VISIBLE);
                    Animation animationFadeOut = AnimationUtils.loadAnimation(getApplicationContext(), R.anim.fadeout);
                    mShotsFiredIV.startAnimation(animationFadeOut);
                    mCombatFeedbackHandler.postDelayed(() -> hideFeedbackView(mShotsFiredIV, View.GONE),
                            HIT_ANIMATION_DURATION_MILLISECONDS);
                }
            } else if (NetMsg.NETMSG_HIT.equals(action)) {
                mRoundConfirmations = incrementCounter(mRoundConfirmations, Globals.MAX_SCOREBOARD_VALUE);
                showHitConfirmation(intent, false, false);
            } else if (NetMsg.NETMSG_OUT.equals(action)) {
                // OUT is the final, successful hit. It still gets the large
                // HIT confirmation rather than looking like a miss.
                mRoundConfirmations = incrementCounter(mRoundConfirmations, Globals.MAX_SCOREBOARD_VALUE);
                showHitConfirmation(intent, false, true);
            } else if (NetMsg.NETMSG_ALREADYDEAD.equals(action)) {
                showHitConfirmation(intent, true, false);
            } else if (NetMsg.NETMSG_ELIMINATED.equals(action)) {
                // Increase score
                mRoundStreaks.onKill();
                mScore = incrementCounter(mScore, Globals.MAX_SCOREBOARD_VALUE);
                String score = "" + mScore;
                mScoreTV.setText(score);
                mScoreIncreaseIV.setVisibility(View.VISIBLE);
                Animation animationFadeOut = AnimationUtils.loadAnimation(getApplicationContext(), R.anim.eliminatedfadeout);
                mScoreIncreaseIV.startAnimation(animationFadeOut);
                mScoreIncreasePlayerNameTV.setVisibility(View.VISIBLE);
                Byte hitPlayerID = intent.getByteExtra(UDPListenerService.INTENT_PLAYERID, (byte)0);
                if (hitPlayerID == 0) {
                    mScoreIncreasePlayerNameTV.setText("");
                } else {
                    mScoreIncreasePlayerNameTV.setText(Globals.getInstance().getPlayerName(hitPlayerID));
                }
                mScoreIncreasePlayerNameTV.startAnimation(animationFadeOut);
                if (mScoreFeedbackCleanup != null)
                    mCombatFeedbackHandler.removeCallbacks(mScoreFeedbackCleanup);
                mScoreFeedbackCleanup = new Runnable() {
                    @Override public void run() {
                        if (mScoreFeedbackCleanup != this)
                            return;
                        mScoreFeedbackCleanup = null;
                        hideFeedbackView(mScoreIncreaseIV, View.GONE);
                        hideFeedbackView(mScoreIncreasePlayerNameTV, View.GONE);
                    }
                };
                mCombatFeedbackHandler.postDelayed(mScoreFeedbackCleanup,
                        ELIMINATED_ANIMATION_DURATION_MILLISECONDS);
                playSound(R.raw.score);
                if (Globals.getInstance().mGameState == Globals.GAME_STATE_RUNNING) {
                    // Score credit is the reliable kill event. Queue this cue
                    // first so it always precedes the streak line.
                    announceEnemyDestroyed();
                    announceKillStreak();
                }
                publishPeerRuntimeState();
                if (Globals.getInstance().mGameMode != Globals.GAME_MODE_FFA
                        && !Globals.getInstance().mCaptureTheFlag) {
                    mTeamScore = incrementCounter(mTeamScore, Globals.MAX_TEAM_SCOREBOARD_VALUE);
                    score = "" + mTeamScore;
                    mTeamScoreTV.setText(score);
                }
                checkPeerScoreLimit();
            } else if (NetMsg.NETMSG_TEAMELIMINATED.equals(action)) {
                if (Globals.getInstance().mGameMode == Globals.GAME_MODE_FFA
                        || Globals.getInstance().mCaptureTheFlag)
                    return;
                // Increase team score in team games
                mTeamScore = incrementCounter(mTeamScore, Globals.MAX_TEAM_SCOREBOARD_VALUE);
                String score = "" + mTeamScore;
                mTeamScoreTV.setText(score);
                checkPeerScoreLimit();
            } else if (NetMsg.NETMSG_TEAMSCORESTATE.equals(action)) {
                if (Globals.getInstance().mGameMode == Globals.GAME_MODE_FFA
                        || Globals.getInstance().mCaptureTheFlag)
                    return;
                mTeamScore = boundedCounter(intent.getIntExtra(NetMsg.INTENT_TEAMSCORE, 0),
                        Globals.MAX_TEAM_SCOREBOARD_VALUE);
                mTeamScoreTV.setText(String.valueOf(mTeamScore));
                checkPeerScoreLimit();
            } else if (NetMsg.NETMSG_CTFSTATE.equals(action)) {
                if (!Globals.getInstance().mCaptureTheFlag)
                    return;
                int[] carriers = {0,
                        intent.getIntExtra(NetMsg.INTENT_CTF_TEAM1_CARRIER, 0),
                        intent.getIntExtra(NetMsg.INTENT_CTF_TEAM2_CARRIER, 0)};
                int localTeam = Globals.getInstance().calcNetworkTeam(
                        Globals.getInstance().mPlayerID);
                int localPlayerID = Globals.getInstance().mPlayerID & 0xff;
                int authoritativeLocalFlag = 0;
                for (int flagTeam = 1; flagTeam <= Globals.GAME_MODE_2TEAMS; flagTeam++) {
                    if (mKnownFlagCarriers[flagTeam] != carriers[flagTeam]
                            && carriers[flagTeam] != 0
                            && localTeam == flagTeam) {
                        setGameVolumeToMaximum();
                        speakRoundVoicePrompt(R.string.ctf_your_flag_stolen_voice);
                    }
                    if (carriers[flagTeam] == localPlayerID)
                        authoritativeLocalFlag = flagTeam;
                    mKnownFlagCarriers[flagTeam] = carriers[flagTeam];
                }
                if (authoritativeLocalFlag != 0) {
                    mCarriedFlagTeam = authoritativeLocalFlag;
                    if (mUDPListenerService != null)
                        mCtfCaptures = Math.max(mCtfCaptures,
                                mUDPListenerService.getLocalCtfCaptures());
                    startFlagSiren();
                }
                if (mCarriedFlagTeam != 0
                        && carriers[mCarriedFlagTeam] != 0
                        && carriers[mCarriedFlagTeam] != localPlayerID) {
                    mCarriedFlagTeam = 0;
                    stopFlagSiren();
                    Toast.makeText(FullscreenActivity.this, R.string.ctf_flag_lost,
                            Toast.LENGTH_LONG).show();
                    publishCtfState();
                }
                int score1 = intent.getIntExtra(NetMsg.INTENT_CTF_TEAM1_SCORE, 0);
                int score2 = intent.getIntExtra(NetMsg.INTENT_CTF_TEAM2_SCORE, 0);
                mKnownCtfScores[1] = score1;
                mKnownCtfScores[2] = score2;
                int teamScore = localTeam == 1 ? score1 : score2;
                mTeamScore = boundedCounter(teamScore, Globals.MAX_TEAM_SCOREBOARD_VALUE);
                mTeamScoreTV.setText(String.valueOf(mTeamScore));
                checkCtfCaptureLimit(score1, score2);
            } else if (NetMsg.NETMSG_INFECTIONSTATE.equals(action)) {
                if (!Globals.getInstance().mInfectionMode)
                    return;
                displayCurrentTeam();
                updateNetworkRosterDisplay();
                int total = intent.getIntExtra(NetMsg.INTENT_INFECTION_TOTAL, 0);
                int infected = intent.getIntExtra(NetMsg.INTENT_INFECTION_INFECTED, 0);
                if (mIsServer && !isDedicatedServerConnection()
                        && Globals.infectionRoundShouldEnd(total, infected)) {
                    endUDPGame();
                    endGame();
                }
            } else if (NetMsg.NETMSG_JOIN.equals(action) || NetMsg.NETMSG_LEAVE.equals(action)
                    || NetMsg.NETMSG_QUIT.equals(action)) {
                updateNetworkRosterDisplay();
                if (Globals.getInstance().mGameMode == Globals.GAME_MODE_FFA && Globals.getInstance().mGameState != Globals.GAME_STATE_NONE && NetMsg.NETMSG_LEAVE.equals(action) && Globals.getPlayerCount() <= 1)
                    endGame(); // Everyone else is out so game is over - this only works in FFA because we don't keep track of who and how many people are on each team
            } else if (GameRelayService.CAPABILITIES_CHANGED.equals(action)) {
                if (mIsServer && mTcpServer != null) mTcpServer.sendAllGameInfo(TcpServer.SEND_ALL);
                else if (mTcpClient != null) mTcpClient.sendLobbyReady();
            } else if (NetMsg.NETMSG_LISTPLAYERS.equals(action)) {
                // A client may go out of range just before START arrives.
                // Joining a host already opts it out of automatic election,
                // so even a completely missed start cannot create a side game.
                if (mUseNetwork && !mIsServer && !mPeerHostCreationPending && mPhoneHostingEnabled)
                    setPhoneHostingEnabled(false);
                if (intent.hasExtra(NetMsg.INTENT_LOBBY_PLAYING) && Globals.getInstance().mServerIP != null
                        && Globals.getInstance().mServerIP.getHostAddress().equals(
                                intent.getStringExtra(UDPListenerService.INTENT_SERVERIP))
                        && allowsMatchHost(Globals.getInstance().mServerIP)) {
                    if (intent.getBooleanExtra(NetMsg.INTENT_LOBBY_PLAYING, false)) {
                        rememberMatch(Globals.getInstance().mServerIP,
                                intent.getStringExtra(NetMsg.INTENT_ROUND_TOKEN));
                    } else if (mMatchSession.active()) {
                        boolean hostBenched = Globals.getInstance().mLocalLobbyBenched;
                        releaseMatch();
                        clearRoundSitOut();
                        if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) endGame();
                        Globals.getInstance().mLocalLobbyBenched = hostBenched;
                    }
                }
                mLastHostBatteryAt = -5_000;
                syncEventControls();
                if (mPlayerNameTV != null) mPlayerNameTV.setText(Globals.getInstance().mPlayerName);
                if (sharedPreferences != null) sharedPreferences.edit().putString(PREF_PLAYER_NAME, Globals.getInstance().mPlayerName).apply();
                mLastEventLockStatus = null;
                if (mReady) {
                    boolean firstRoster = !mLobbyJoined;
                    if (!mLobbyJoined && !mIsServer && mTcpClient != null)
                        mTcpClient.sendLobbyReady();
                    mLobbyJoined = true;
                    mLobbyNotice = null;
                    endUDPScanning();
                    updateNetworkRosterDisplay();
                    setTeamFromLobby(firstRoster);
                    updateTeamAssignmentScanButton();
                    updatePowerupScanButton();
                    if (!mIsServer && Globals.getInstance().mGameState == Globals.GAME_STATE_NONE) {
                        setGameLimit();
                        setNetworkMenu(NETWORK_TYPE_JOINED);
                        if (Globals.getInstance().mServerIP != null) {
                            String ip = Globals.getInstance().mServerIP.toString();
                            if (ip.startsWith("/")) ip = ip.substring(1);
                            mServerIPTV.setText(getString(R.string.server_status_connected_to, ip));
                            mServerIPTV.setVisibility(View.VISIBLE);
                        }
                        if (isDedicatedServerConnection()) {
                            mPlayerDataButton.setVisibility(View.VISIBLE);
                            mNetworkStatusIV.setVisibility(View.VISIBLE);
                            mNetworkStatusIV.setImageResource(R.drawable.ic_network_connected_24dp);
                        }
                    }
                    boolean dedicatedServer = isDedicatedServerConnection();
                    int serverGameState = dedicatedServer
                            ? intent.getIntExtra(NetMsg.INTENT_GAMESTATE, Globals.GAME_STATE_ELIMINATED)
                            : Globals.GAME_STATE_ELIMINATED;
                    boolean hasGameUpdate = intent.getBooleanExtra(NetMsg.INTENT_HASGAMEUPDATE, false);
                    int deaths = boundedCounter(intent.getIntExtra(NetMsg.INTENT_ELIMINATIONS, 0),
                            Globals.MAX_SCOREBOARD_VALUE);
                    long timeRemaining = hasGameUpdate ? intent.getLongExtra(NetMsg.INTENT_TIMEREMAINING, -1) : -1;
                    boolean synchronizedStart = intent.hasExtra(NetMsg.INTENT_START_AT);
                    long synchronizedEnd = intent.getLongExtra(NetMsg.INTENT_END_AT, 0);
                    boolean roundExpired = synchronizedStart
                            ? synchronizedEnd > 0 && synchronizedEnd <= SystemClock.elapsedRealtime() : timeRemaining == 0;
                    boolean outOfLives = hasGameUpdate && mHasLivesLimit && deaths >= mLives;
                    boolean roundInProgress = Globals.getInstance().mGameState != Globals.GAME_STATE_NONE
                            || (dedicatedServer && serverGameState == Globals.GAME_STATE_RUNNING);
                    boolean serverRoundEnded = dedicatedServer && serverGameState == Globals.GAME_STATE_NONE;
                    if (intent.getBooleanExtra(LiveJoin.INTENT, false)
                            && Globals.getInstance().mGameState == Globals.GAME_STATE_NONE && !roundExpired) {
                        startGame(intent);
                    } else if (dedicatedServer) {
                        if (serverRoundEnded && Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) {
                            endGame();
                        } else if (serverGameState == Globals.GAME_STATE_RUNNING
                                && Globals.getInstance().mGameState == Globals.GAME_STATE_NONE
                                && !Globals.getInstance().mLocalLobbyBenched
                                && !outOfLives && !roundExpired) {
                            // Initialize the round first; startGame resets the local score counters.
                            startGame(intent);
                        }
                    }
                    if (hasGameUpdate) {
                        mScore = boundedCounter(intent.getIntExtra(NetMsg.INTENT_SCORE, 0),
                                Globals.MAX_SCOREBOARD_VALUE);
                        String score = "" + mScore;
                        mScoreTV.setText(score);
                        // The server counts deaths; the local HUD counts remaining lives when limited.
                        mEliminationCount = mHasLivesLimit ? Math.max(0, mLives - deaths) : deaths;
                        mEliminationCountTV.setText(String.valueOf(mEliminationCount));
                        if (Globals.getInstance().mGameMode != Globals.GAME_MODE_FFA) {
                            mTeamScore = boundedCounter(intent.getIntExtra(NetMsg.INTENT_TEAMSCORE, 0),
                                    Globals.MAX_TEAM_SCOREBOARD_VALUE);
                            score = "" + mTeamScore;
                            mTeamScoreTV.setText(score);
                        }
                        if (outOfLives && roundInProgress && !serverRoundEnded) {
                            finishOutOfLives();
                        } else if (synchronizedStart && roundInProgress && !serverRoundEnded) {
                            if (synchronizedEnd > 0)
                                startGameCountdownMillis(Math.max(0, synchronizedEnd - SystemClock.elapsedRealtime()));
                        } else if (timeRemaining >= 0 && roundInProgress && !serverRoundEnded) {
                            if (timeRemaining == 0)
                                finishTimedGame();
                            else if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
                                startGameCountdown(timeRemaining);
                        }
                    }
                    if (dedicatedServer) {
                        if (Globals.getInstance().mOnlyServerSettings
                                || Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) {
                            mFiringModeButton.setVisibility(View.GONE);
                            mStartGameButton.setVisibility(View.GONE);
                            mPlayerSettingsButton.setVisibility(View.GONE);
                        } else {
                            mFiringModeButton.setVisibility(View.VISIBLE);
                            mStartGameButton.setVisibility(View.VISIBLE);
                            mPlayerSettingsButton.setVisibility(View.VISIBLE);
                        }
                        updateTeamAssignmentScanButton();
                    }
                }
            } else if (NetMsg.NETMSG_PLAYERDATAUPDATE.equals(action)) {
                String playerData = intent.getStringExtra(NetMsg.INTENT_PLAYERDATA);
                if (playerData != null) captureFinalClientScoreboard(playerData);
                if (playerData != null && mActivityResumed && mPlayerDataRequestedUntil > 0
                        && SystemClock.elapsedRealtime() <= mPlayerDataRequestedUntil) {
                    mPlayerDataRequestedUntil = 0;
                    displayPlayerData(playerData);
                }
            } else if (NetMsg.NETMSG_STARTGAME.equals(action)) {
                if (mIsServer && intent.hasExtra(NetMsg.INTENT_ROUND_ID) && mTcpServer != null) {
                    Intent scheduled = mTcpServer.getScheduledGameStart();
                    if (scheduled == null || scheduled.getLongExtra(NetMsg.INTENT_ROUND_ID, 0)
                            != intent.getLongExtra(NetMsg.INTENT_ROUND_ID, -1))
                        return;
                }
                if (mUseNetwork && mReady && Globals.getInstance().mGameState == Globals.GAME_STATE_NONE) {
                    startGame(intent);
                    // An ENDGAME received between the TCP start broadcast and
                    // this activity becoming active is deliberately silent in
                    // UDPListenerService. Apply it only after startGame has
                    // installed the matching peer-round token.
                    consumePendingPeerEndGame();
                }
            } else if (NetMsg.NETMSG_CLOCKSYNCWAITING.equals(action)) {
                Toast.makeText(getApplicationContext(), R.string.clock_sync_waiting, Toast.LENGTH_SHORT).show();
            } else if (NetMsg.NETMSG_ENDGAME.equals(action)) {
                releaseMatch();
                boolean clientTerminalEnd = !mIsServer && (tcpTerminal || tcpRoundEnd
                        || mTcpClient == null || !mTcpClient.hasLobbyConnection());
                if (clientTerminalEnd) {
                    mClientRoundEndDelivered = true;
                    mClientRoundEndOutcome = mClientFinalScoreboardOutcome != null
                            ? mClientFinalScoreboardOutcome : completedRoundOutcome();
                }
                // Recognize server-initiated ends too (for example the last
                // client leaving), without treating a peer UDP end as ordered.
                mPeerOrderedEndDelivered = mIsServer
                        && intent.getBooleanExtra(TcpServer.EXTRA_ROUND_REPORTS_DELIVERED, false);
                clearRoundSitOut();
                mLobbyNotice = null;
                if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE || canRetainLobbyAfterRound())
                    endGame();
                else if (mReady) {
                    mReady = false;
                    setReady(false);
                }
            } else if (NetMsg.NETMSG_ERROR.equals(action)) {
                String errorMessage = intent.getStringExtra(UDPListenerService.INTENT_MESSAGE);
                if (errorMessage != null && !errorMessage.isEmpty()) {
                    Toast.makeText(getApplicationContext(), errorMessage, Toast.LENGTH_SHORT).show();
                } else {
                    Log.d(TAG, "No error message given");
                }
            } else if (NetMsg.NETMSG_VERSIONERROR.equals(action)) {
                Toast.makeText(getApplicationContext(), getString(R.string.error_udp_version), Toast.LENGTH_SHORT).show();
                if (!mMatchSession.active() && Globals.getInstance().mGameState != Globals.GAME_STATE_NONE)
                    endGame();
                mReady = false;
                setReady(false);
            } else if (NetMsg.NETMSG_SAMETEAM.equals(action)) {
                Toast.makeText(getApplicationContext(), getString(R.string.error_same_id), Toast.LENGTH_SHORT).show();
                mReady = false;
                setReady();
            } else if (NetMsg.NETMSG_QRJOINREJECTED.equals(action)) {
                Globals.getInstance().mRequestedJoinTeam = 0;
                mReady = mLobbyJoined = mLobbyTakeoverPending = false;
                mLobbyNotice = getString(R.string.lobby_qr_join_rejected);
                Toast.makeText(context, R.string.lobby_qr_join_rejected, Toast.LENGTH_LONG).show();
                setReady(false);
            } else if (NetMsg.NETMSG_FAILEDTOJOIN.equals(action)) {
                recordLobbyConnectionFailure();
                Globals.getInstance().mRequestedJoinTeam = 0;
                mLobbyNotice = getString(R.string.lobby_searching);
                boolean failedPeerHostCreation = mPeerHostCreationPending;
                if (failedPeerHostCreation) mResumePeerHostSince = -1;
                mPeerHostCreationPending = false;
                mPeerUdpServerStarting = false;
                mLobbyTakeoverPending = false;
                // Only the peer-host flow owns a provisional TCP listener. A
                // normal failed join must not tear down an unrelated listener.
                if (failedPeerHostCreation && mTcpServer != null)
                    mTcpServer.cancelServer();
                mReady = false;
                setReady(false);
            } else if (NetMsg.NETMSG_TCPSERVERREADY.equals(action)) {
                startPeerUdpServerIfTcpReady();
            } else if (NetMsg.NETMSG_TCPSERVERFAILED.equals(action)) {
                // Ignore an old failure after a replacement listener is ready.
                if (mPeerHostCreationPending && (mTcpServer == null || !mTcpServer.isTcpServerReady())) {
                    recordLobbyConnectionFailure();
                    mResumePeerHostSince = -1;
                    mPeerHostCreationPending = false;
                    mPeerUdpServerStarting = false;
                    if (mUDPListenerService != null)
                        mUDPListenerService.cancelServer();
                    if (mTcpServer != null)
                        mTcpServer.cancelServer();
                    mReady = false;
                    mIsServer = false;
                    setReady(false);
                    Toast.makeText(getApplicationContext(), R.string.error_host_start, Toast.LENGTH_SHORT).show();
                }
            } else if (NetMsg.NETMSG_SERVERCREATED.equals(action)) {
                if (mIsServer)
                    return;
                if (mMatchSession.active()) {
                    if (mUDPListenerService != null) mUDPListenerService.cancelServer();
                    if (mTcpServer != null) mTcpServer.stopTcpServer();
                    mPeerHostCreationPending = mPeerUdpServerStarting = false;
                    mReady = false;
                    return;
                }
                if (mTcpServer == null || !mTcpServer.isTcpServerReady()
                        || (!mPeerHostCreationPending && !mPeerUdpServerStarting)) {
                    // UDP can finish its asynchronous startup after its TCP
                    // listener has failed or been cancelled. Do not expose a
                    // lobby that peers cannot join.
                    if (mUDPListenerService != null)
                        mUDPListenerService.cancelServer();
                    return;
                }
                mPeerHostCreationPending = false;
                mPeerUdpServerStarting = false;
                mReady = true;
                mIsServer = true;
                mLobbyTarget = Globals.getInstance().mServerIP;
                mLobbyConnectionDeadline = SystemClock.elapsedRealtime() + SharedLobby.CONNECTION_TIMEOUT_MS;
                mTcpServer.setLobbyHostRole(mManualPhoneHost, mUDPListenerService.hostStartedAt());
                mResumePeerHostSince = -1;
                mLobbyJoined = true;
                mLobbyNotice = null;
                setReady();
                updateNetworkRosterDisplay();
                if (mUDPListenerService != null)
                    mUDPListenerService.inviteNearbyLobbyPlayers();
                if (Globals.getInstance().mServerIP != null) {
                    String ip = Globals.getInstance().mServerIP.toString();
                    if (ip.startsWith("/"))
                        ip = ip.substring(1);
                    mServerIPTV.setText(getString(R.string.server_status_serving_on, ip));
                    mServerIPTV.setVisibility(View.VISIBLE);
                }
                setNetworkMenu(NETWORK_TYPE_SERVING);
            } else if (NetMsg.NETMSG_SERVERUNREACHABLE.equals(action)) {
                // A player moving out of hub range must not produce repeated
                // cancellation toasts or end an otherwise active round.
                if (mIsServer) return;
                if (mClientRoundEndPending && (mTcpClient == null || !mTcpClient.hasLobbyConnection())) {
                    mClientRoundEndDelivered = true;
                    endGame();
                    return;
                }
                mNetworkStatusIV.setImageResource(R.drawable.ic_network_disconnected_24dp);
                mLobbyJoined = false;
                if (Globals.getInstance().mGameState == Globals.GAME_STATE_NONE) {
                    recordLobbyConnectionFailure();
                    mReady = false;
                    setReady(false);
                    mLobbyNotice = getString(R.string.lobby_reconnecting);
                }
            } else if (NetMsg.NETMSG_SERVERCANCEL.equals(action)) {
                if (mMatchSession.active()) {
                    mLobbyJoined = false;
                    mLobbyNotice = getString(R.string.match_reconnecting);
                    if (Globals.getInstance().mGameState == Globals.GAME_STATE_NONE) mReady = false;
                    renderLobby();
                    return;
                }
                if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) {
                    endGame();
                } else {
                    mReady = false;
                    setReady(false);
                }
                Toast.makeText(getApplicationContext(), getString(R.string.error_server_cancel), Toast.LENGTH_SHORT).show();
            } else if (NetMsg.NETMSG_SERVERREPLY.equals(action)) {
                applyServerAssignedPlayerID(intent.getByteExtra(UDPListenerService.INTENT_PLAYERID,
                        (byte) 0));
                if (mTcpClient != null) {
                    if (mLobbyTakeoverPending) {
                        mLobbyTakeoverPending = false;
                        mTcpClient.restartAfterHostTakeover();
                    } else {
                        mTcpClient.startTcpClient();
                    }
                }
            } else if (NetMsg.NETMSG_NETWORKCONNECTED.equals(action)) {
                mNetworkStatusIV.setImageResource(R.drawable.ic_network_connected_24dp);
            } else if (NetMsg.NETMSG_NETWORKDISCONNECTED.equals(action)) {
                mNetworkStatusIV.setImageResource(R.drawable.ic_network_disconnected_24dp);
                mLobbyJoined = false;
            } else if (NetMsg.NETMSG_PLAYERSETTINGSUPDATE.equals(action)) {
                updatePlayerSettings();
            } else if (NetMsg.NETMSG_PLAYERTRANSFERRED.equals(action)) {
                releaseMatch();
                syncEventControls();
                if (Globals.getInstance().mGameState != Globals.GAME_STATE_NONE) endGame();
                mUseHubAutoJoin = false;mUseNetwork = false;mReady = false;mLobbyJoined = false;
                if (mRecoilWifiAutoJoiner != null) mRecoilWifiAutoJoiner.stop();
                if (mUDPListenerService != null) mUDPListenerService.stopListen();
                mLobbyNotice = getString(R.string.event_transferred);
                renderLobby();
            } else if (NetMsg.NETMSG_BATTERYREQUEST.equals(action)) {
                mLastHostBatteryAt = -5_000;publishHostBatteryStatus();
            } else if (NetMsg.NETMSG_BALANCEDLOBBY.equals(action)) {
                updateNetworkRosterDisplay();
                displayCurrentTeam();
                updateTeamAssignmentScanButton();
                renderLobby();
            }
        }
    };

    private static boolean isPeerRoundScopedAction(String action) {
        return NetMsg.NETMSG_ELIMINATED.equals(action)
                || NetMsg.NETMSG_TEAMELIMINATED.equals(action)
                || NetMsg.NETMSG_TEAMSCORESTATE.equals(action)
                || NetMsg.NETMSG_CTFSTATE.equals(action)
                || NetMsg.NETMSG_INFECTIONSTATE.equals(action)
                || NetMsg.NETMSG_LEAVE.equals(action)
                || NetMsg.NETMSG_ENDGAME.equals(action);
    }

    private boolean isCurrentPeerRoundEvent(Intent intent) {
        String token = intent.getStringExtra(NetMsg.INTENT_ROUND_TOKEN);
        return token != null && token.equals(mActivePeerRoundToken);
    }

    private void checkPeerScoreLimit() {
        Globals globals = Globals.getInstance();
        // Dedicated games use the server's authoritative totals. Sending ENDGAME
        // here can be interpreted as LEAVE when server-only settings are enabled.
        if (isDedicatedServerConnection() || globals.mInfectionMode
                || (globals.mGameLimit & Globals.GAME_LIMIT_SCORE) == 0
                || globals.mScoreLimit <= 0)
            return;
        int winningScore = globals.mGameMode == Globals.GAME_MODE_FFA ? mScore : mTeamScore;
        if (winningScore >= globals.mScoreLimit) {
            endUDPGame();
            endGame();
        }
    }

    private void checkCtfCaptureLimit(int team1Score, int team2Score) {
        Globals globals = Globals.getInstance();
        if (!globals.mCaptureTheFlag || !mIsServer || isDedicatedServerConnection()
                || (globals.mGameLimit & Globals.GAME_LIMIT_SCORE) == 0
                || globals.mScoreLimit <= 0
                || Math.max(team1Score, team2Score) < globals.mScoreLimit)
            return;
        endUDPGame();
        endGame();
    }

    private static IntentFilter makeUDPUpdateIntentFilter() {
        final IntentFilter intentFilter = new IntentFilter();
        intentFilter.addAction(NetMsg.NETMSG_SHOTFIRED);
        intentFilter.addAction(NetMsg.NETMSG_HIT);
        intentFilter.addAction(NetMsg.NETMSG_OUT);
        intentFilter.addAction(NetMsg.NETMSG_ALREADYDEAD);
        intentFilter.addAction(NetMsg.NETMSG_ELIMINATED);
        intentFilter.addAction(NetMsg.NETMSG_JOIN);
        intentFilter.addAction(NetMsg.NETMSG_FAILEDTOJOIN);
        intentFilter.addAction(NetMsg.NETMSG_QRJOINREJECTED);
        intentFilter.addAction(NetMsg.NETMSG_LEAVE);
        intentFilter.addAction(NetMsg.NETMSG_QUIT);
        intentFilter.addAction(NetMsg.NETMSG_LISTPLAYERS);
        intentFilter.addAction(NetMsg.NETMSG_PLAYERDATAUPDATE);
        intentFilter.addAction(NetMsg.NETMSG_GAMEINVITE);
        intentFilter.addAction(NetMsg.NETMSG_SHAREDLOBBY);
        intentFilter.addAction(NetMsg.NETMSG_LOBBYWAIT);
        intentFilter.addAction(NetMsg.NETMSG_LOBBYINVITE);
        intentFilter.addAction(NetMsg.NETMSG_HOSTTAKEOVER);
        intentFilter.addAction(NetMsg.NETMSG_STARTGAME);
        intentFilter.addAction(NetMsg.NETMSG_CLOCKSYNCWAITING);
        intentFilter.addAction(NetMsg.NETMSG_ENDGAME);
        intentFilter.addAction(NetMsg.NETMSG_ROUNDCOMPLETE);
        intentFilter.addAction(NetMsg.NETMSG_ENDVOTE);
        intentFilter.addAction(NetMsg.NETMSG_PEERHOSTCHANGED);
        intentFilter.addAction(NetMsg.NETMSG_ERROR);
        intentFilter.addAction(NetMsg.NETMSG_VERSIONERROR);
        intentFilter.addAction(NetMsg.NETMSG_SAMETEAM);
        intentFilter.addAction(GameRelayService.CAPABILITIES_CHANGED);
        intentFilter.addAction(NetMsg.NETMSG_SERVERCREATED);
        intentFilter.addAction(NetMsg.NETMSG_SERVERCANCEL);
        intentFilter.addAction(NetMsg.NETMSG_SERVERUNREACHABLE);
        intentFilter.addAction(NetMsg.NETMSG_TCPSERVERREADY);
        intentFilter.addAction(NetMsg.NETMSG_TCPSERVERFAILED);
        intentFilter.addAction(NetMsg.NETMSG_SERVERREPLY);
        intentFilter.addAction(NetMsg.NETMSG_TEAMELIMINATED);
        intentFilter.addAction(NetMsg.NETMSG_TEAMSCORESTATE);
        intentFilter.addAction(NetMsg.NETMSG_CTFSTATE);
        intentFilter.addAction(NetMsg.NETMSG_POWERUP);
        intentFilter.addAction(NetMsg.NETMSG_INFECTIONSTATE);
        intentFilter.addAction(NetMsg.NETMSG_RESPAWNGRANTED);
        intentFilter.addAction(NetMsg.NETMSG_NETWORKCONNECTED);
        intentFilter.addAction(NetMsg.NETMSG_NETWORKDISCONNECTED);
        intentFilter.addAction(NetMsg.NETMSG_PLAYERSETTINGSUPDATE);
        intentFilter.addAction(NetMsg.NETMSG_PLAYERTRANSFERRED);
        intentFilter.addAction(NetMsg.NETMSG_BATTERYREQUEST);
        intentFilter.addAction(NetMsg.NETMSG_BALANCEDLOBBY);
        intentFilter.addAction(NetMsg.NETMSG_GPSLOCUPDATE);
        intentFilter.addAction(NetMsg.NETMSG_GPSSETTING);
        return intentFilter;
    }
    //TODO player presets
    private void displayAllNetworkingOptions(boolean enabled) {
        int visibility = enabled ? View.VISIBLE : View.INVISIBLE;
        mGameModeLabelTV.setVisibility(visibility);
        mGameModeTV.setVisibility(visibility);
        mScoreLabelTV.setVisibility(visibility);
        mScoreTV.setVisibility(visibility);
        mPlayerNameTV.setVisibility(visibility);
        mServerIPTV.setVisibility(View.GONE);
        if (Globals.getInstance().mGameMode != Globals.GAME_MODE_FFA) {
            mTeamScoreLabelTV.setVisibility(visibility);
            mTeamScoreTV.setVisibility(visibility);
        } else {
            mTeamScoreLabelTV.setVisibility(View.INVISIBLE);
            mTeamScoreTV.setVisibility(View.INVISIBLE);
        }
    }
    //TODO player presets
    private void displayInGameNetworkingOptions() {
        displayAllNetworkingOptions(false);
        mNetworkPlayerCountTV.setVisibility(View.VISIBLE);
        mGameModeLabelTV.setVisibility(View.VISIBLE);
        mGameModeTV.setVisibility(View.VISIBLE);
        mScoreLabelTV.setVisibility(View.VISIBLE);
        mScoreTV.setVisibility(View.VISIBLE);
        mEndNetworkGameButton.setVisibility(View.VISIBLE);
        if (Globals.getInstance().mGameMode != Globals.GAME_MODE_FFA) {
            mTeamScoreLabelTV.setVisibility(View.VISIBLE);
            mTeamScoreTV.setVisibility(View.VISIBLE);
        }
    }
//TODO player presets
    private void displayPlayerData(final String message) {
        if (message == null || isFinishing() || isDestroyed()) return;
        if (!mPlayerDataDialogActive.compareAndSet(false, true)) {
            Log.w(TAG, "Ignoring duplicate player-data response while a scoreboard is active");
            return;
        }
        new Thread(() -> {
            boolean dialogPosted = false;
            PlayerDisplayData[] playerDisplayData = new PlayerDisplayData[Globals.MAX_PLAYER_ID + 2];
            for (int x = 1; x <= Globals.MAX_PLAYER_ID; x++)
                playerDisplayData[x] = null;

            boolean hasSemaphore = false;
            long[] teamPoints = new long[4];
            boolean[] seenPlayers = new boolean[Globals.MAX_PLAYER_ID + 1];
            for (int i = 0; i < 4; i++)
                teamPoints[i] = 0;
            try {
                JSONObject json = TcpJson.parseObject(message);
                JSONArray players = json.getJSONArray(TcpServer.JSON_PLAYERDATA);
                if (players.length() > Globals.MAX_PLAYER_ID)
                    throw new JSONException("Too many players in player-data response");
                Globals.getInstance().getmPlayerSettingsSemaphore();
                hasSemaphore = true;
                for (int x = 0; x < players.length(); x++) {
                    JSONObject player = players.getJSONObject(x);
                    PlayerDisplayData playerData = new PlayerDisplayData();
                    int rawPlayerID = TcpJson.getInt(player, TcpServer.JSON_PLAYERID);
                    if (!Globals.isValidPlayerID(rawPlayerID) || rawPlayerID <= 0
                            || rawPlayerID >= playerDisplayData.length || seenPlayers[rawPlayerID]) {
                        Log.w(TAG, "Ignoring player data for invalid player ID " + rawPlayerID);
                        throw new JSONException("Invalid player ID in player-data response");
                    }
                    seenPlayers[rawPlayerID] = true;
                    playerData.playerID = (byte) rawPlayerID;
                    playerData.playerName = TcpJson.getPlayerName(player, TcpServer.JSON_PLAYERNAME);
                    playerData.points = TcpJson.getInt(player, TcpServer.JSON_PLAYERPOINTS);
                    if (playerData.points < 0 || playerData.points > TcpClient.MAX_SCOREBOARD_VALUE)
                        throw new JSONException("Invalid player points in player-data response");
                    if (Globals.getInstance().mGameMode != Globals.GAME_MODE_FFA) {
                        int team = Globals.getInstance().calcNetworkTeam(playerData.playerID);
                        if (team >= 1 && team <= teamPoints.length)
                            teamPoints[team - 1] += playerData.points;
                    }
                    playerData.eliminated = TcpJson.getInt(player, TcpServer.JSON_PLAYERELIMINATED);
                    if (playerData.eliminated < 0 || playerData.eliminated > TcpClient.MAX_SCOREBOARD_VALUE)
                        throw new JSONException("Invalid eliminations in player-data response");
                    Globals.PlayerSettings playerSettings = Globals.getInstance().mPlayerSettings.get(playerData.playerID);
                    if (playerSettings == null) {
                        playerData.overrideLives = false;
                        playerData.lives = 0;
                    } else {
                        playerData.overrideLives = playerSettings.overrideLives;
                        playerData.lives = playerSettings.lives;
                    }
                    playerDisplayData[playerData.playerID] = playerData;
                }
                Globals.getInstance().mPlayerSettingsSemaphore.release();
                hasSemaphore = false;
            } catch (JSONException | RuntimeException e) {
                Log.w(TAG, "Ignoring invalid player-data response", e);
                if (hasSemaphore)
                    Globals.getInstance().mPlayerSettingsSemaphore.release();
                mPlayerDataDialogActive.set(false);
                return;
            }
            try {
                if (Globals.getInstance().mGameMode != Globals.GAME_MODE_FFA) {
                    String total;
                    if (Globals.getInstance().mGameMode == Globals.GAME_MODE_2TEAMS) {
                        total = getString(R.string.player_list_team2_total, teamPoints[0], teamPoints[1]);
                    } else {
                        total = getString(R.string.player_list_team4_total, teamPoints[0], teamPoints[1], teamPoints[2], teamPoints[3]);
                    }
                    playerDisplayData[Globals.MAX_PLAYER_ID + 1] = new PlayerDisplayData();
                    playerDisplayData[Globals.MAX_PLAYER_ID + 1].playerName = total;
                }
                final PlayerDisplayDataListAdapter playerDisplayListAdapter = new PlayerDisplayDataListAdapter(FullscreenActivity.this, playerDisplayData, true);
                runOnUiThread(() -> {
                    try {
                        if (!mActivityResumed || isFinishing() || isDestroyed()) {
                            mPlayerDataDialogActive.set(false);
                            return;
                        }
                        AlertDialog.Builder alertDialog = new AlertDialog.Builder(FullscreenActivity.this);
                        alertDialog.setNegativeButton(R.string.ok,
                                (dialog, id) -> dialog.cancel());
                        LayoutInflater inflater = getLayoutInflater();
                        View view = inflater.inflate(R.layout.player_data_dialog, null);
                        alertDialog.setView(view);
                        ListView listView = view.findViewById(R.id.player_list);
                        listView.setAdapter(playerDisplayListAdapter);
                        AlertDialog dialog = alertDialog.create();
                        dialog.setOnDismissListener(ignored -> mPlayerDataDialogActive.set(false));
                        dialog.show();
                    } catch (RuntimeException e) {
                        Log.w(TAG, "Unable to display player-data response", e);
                        mPlayerDataDialogActive.set(false);
                    }
                });
                dialogPosted = true;
            } catch (RuntimeException e) {
                Log.w(TAG, "Unable to prepare player-data response", e);
            } finally {
                if (!dialogPosted)
                    mPlayerDataDialogActive.set(false);
            }
        }).start();
    }
//TODO presets ??
    private void updatePlayerSettings() {
        // Reapply at the last point before programming the weapon. This prevents a saved profile
        // or stale network frame from creating a different magazine, reload, recoil, or fire mode.
        if (Globals.getInstance().mTournamentMode)
            Globals.getInstance().applyTournamentRules();
        applyBossWeaponRole();
        if (Globals.getInstance().mTournamentMode)
            setRecoil(true);
        updateGameModeDisplay();
        mHealthLabelTV.setText(getString(R.string.health_label, Globals.getInstance().mFullHealth));
        mShotsRemainingLabelTV.setText(getString(R.string.shots_remaining_label,
                activeMagazineSize(), (Globals.getInstance().mDamage * -1)));
        setGameLimit();
        // Firing range can change even when the current shot mode is still permitted.
        setShotMode(mCurrentShotMode);
        getFiringMode();
    }
}
