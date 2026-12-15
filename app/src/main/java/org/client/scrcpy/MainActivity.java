package org.client.scrcpy;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Sensor;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.InputType;
import android.transition.AutoTransition;
import android.transition.TransitionManager;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.Surface;
import android.view.PixelCopy;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.PopupMenu;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListPopupWindow;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.client.scrcpy.WirelessQrPairingDialog;
import org.client.scrcpy.usb.AdbConnection;
import org.client.scrcpy.usb.UsbAdb;
import org.client.scrcpy.utils.AdbHelper;
import org.client.scrcpy.utils.PreUtils;
import org.client.scrcpy.utils.Progress;
import org.client.scrcpy.utils.ResolutionHelper;
import org.client.scrcpy.utils.SessionLog;
import org.client.scrcpy.utils.ThreadUtils;
import org.client.scrcpy.utils.Util;
import org.json.JSONArray;
import org.json.JSONException;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;


public class MainActivity extends Activity implements Scrcpy.ServiceCallbacks, SensorEventListener {

    // 是否直接连接远程
    public final static String START_REMOTE = "start_remote_headless";

    private boolean headlessMode = false;  // 是否为无头模式，不显示操作选项等
    private int screenWidth;
    private int screenHeight;
    private boolean landscape = false;
    private boolean first_time = true;
    private boolean result_of_Rotation = false;
    private boolean serviceBound = false;
    private boolean serviceBinding = false;
    private boolean mirrorExitInProgress = false;
    // 如果 pause 切换到后台，断开后，自动重连
    // 该状态禁止保存恢复
    private boolean resumeScrcpy = false;
    SensorManager sensorManager;
    private SendCommands sendCommands;
    private int videoBitrate;
    private int delayControl;
    private String videoCodec = Options.CODEC_H264;
    private String videoEncoder = "";
    private int videoFrameRate = 60;
    private Context context;
    private String serverAdr = null;
    private SurfaceView surfaceView;
    private Surface surface;
    private org.json.JSONObject pendingDeviceSettings = new org.json.JSONObject();
    private SurfaceHolder.Callback surfaceCallback;
    private Scrcpy scrcpy;
    private long timestamp = 0;
    private OnBackInvokedCallback backInvokedCallback;

    private LinearLayout linearLayout;

// USB ADB support
    private static final String ACTION_USB_PERMISSION = "org.client.scrcpy.USB_PERMISSION";

    private UsbManager usbManager;
    private UsbAdb usbAdb;

    private final BroadcastReceiver usbPermissionReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!ACTION_USB_PERMISSION.equals(intent.getAction())) {
                return;
            }
            UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
            if (granted && device != null) {
                startUsbConnect(device);
            } else {
                Progress.closeDialog();
                Toast.makeText(MainActivity.this, R.string.usb_permission_denied,
                        Toast.LENGTH_SHORT).show();
            }
        }

    };

    private boolean autoResolutionEnabled = false;
    private ResolutionHelper.LimitSource resolutionLimitSource = null;

    private volatile boolean statusMonitorActive = false;
    private volatile int statusCheckGeneration = 0;

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName componentName, IBinder iBinder) {
            scrcpy = ((Scrcpy.MyServiceBinder) iBinder).getService();
            serviceBound = true;
            serviceBinding = false;
            if (mirrorExitInProgress || isFinishing()) {
                scrcpy.StopService();
                scrcpy = null;
                serviceBound = false;
                serviceBinding = false;
                try { unbindService(serviceConnection); } catch (Exception ignored) { }
                return;
            }
            scrcpy.setServiceCallbacks(MainActivity.this);
            if (first_time) {
                if (!Progress.isShowing()) {
                    Progress.showDialog(MainActivity.this, getString(R.string.please_wait));
                }
                scrcpy.start(surface, Scrcpy.LOCAL_IP + ":" + Scrcpy.LOCAL_FORWART_PORT,
                        screenHeight, screenWidth, delayControl,
                        PreUtils.get(MainActivity.this, Constant.AUDIO_FORWARD, true),
                        videoCodec, serverAdr, videoBitrate, videoFrameRate);
                ThreadUtils.workPost(() -> {
                    long connectionTimeout = EngineManager.isOfficialSelected(MainActivity.this)
                            ? 30000L : SendCommands.WAIT_TIME;
                    boolean success = AdbHelper.executeWithTimeout(() -> {
                        while (!scrcpy.check_socket_connection() && !scrcpy.hasConnectionFailed()) {
                            try {
                                Thread.sleep(10);
                            } catch (InterruptedException e) {
                                break;
                            }
                        }
                    }, connectionTimeout, TimeUnit.MILLISECONDS);
                    ThreadUtils.post(() -> {
                        Progress.closeDialog();
                        if (!success || !scrcpy.check_socket_connection()) {
                            if (serviceBound) {
                                showMainView();
                            }
                            Toast.makeText(context, "Connection Timed out 2", Toast.LENGTH_SHORT).show();
                        } else {
                            first_time = false;
                            applyClientOrientationFromRemote();
                            refreshMirrorLayout();
                            connectSuccessExt();
                        }
                    });
                });
            } else {
                scrcpy.setParms(surface, screenWidth, screenHeight);
                refreshMirrorLayout();
                connectSuccessExt();
            }
            // set_display_nd_touch();
        }

        @Override
        public void onServiceDisconnected(ComponentName componentName) {
            serviceBound = false;
            serviceBinding = false;
            scrcpy = null;
        }
    };

    private void showMainView() {
        showMainView(false);
    }

    // userDisconnect ：是否为用户手动断开连接
    private void showMainView(boolean userDisconnect) {
        if (mirrorExitInProgress) return;
        mirrorExitInProgress = true;
        timestamp = 0;
        resumeScrcpy = false;
        // Detach the UI immediately. Service shutdown, decoder release and USB
        // transport teardown can block, so none of them may run on the main thread.
        final Scrcpy activeScrcpy = scrcpy;
        final UsbAdb activeUsbAdb = usbAdb;
        scrcpy = null;
        usbAdb = null;
        MirrorSessionNotification.cancel(this);

        if (serviceBinding || serviceBound) {
            try {
                unbindService(serviceConnection);
            } catch (Exception e) {
                Log.w("Scrcpy", "Service was already unbound during mirror exit", e);
            }
        }
        serviceBinding = false;
        serviceBound = false;

        if (surfaceView != null && surfaceCallback != null) {
            surfaceView.getHolder().removeCallback(surfaceCallback);
        }
        surfaceView = null;
        surfaceCallback = null;
        surface = null;

        // Return to the app before releasing MediaCodec / sockets / USB bulk I/O.
        scrcpy_main();
        connectExitExt(userDisconnect);

        Thread shutdownThread = new Thread(() -> {
            try {
                if (activeScrcpy != null) {
                    activeScrcpy.StopService();
                } else {
                    stopService(new Intent(MainActivity.this, Scrcpy.class));
                }
            } catch (Exception e) {
                Log.w("Scrcpy", "Background service shutdown failed", e);
            } finally {
                if (activeUsbAdb != null) {
                    try {
                        activeUsbAdb.close();
                    } catch (Exception e) {
                        Log.w("Scrcpy", "Background USB close failed", e);
                    }
                }
                mirrorExitInProgress = false;
            }
        }, "KiwaMirror-session-shutdown");
        shutdownThread.start();
    }

    @SuppressLint("SourceLockedOrientationActivity")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (PreUtils.get(this, "keep_screen_on", false)) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        this.context = this;
        usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        setTitle(getString(R.string.app_name));
        if (savedInstanceState != null) {
            first_time = savedInstanceState.getBoolean("first_time");
            landscape = savedInstanceState.getBoolean("landscape");
            headlessMode = savedInstanceState.getBoolean("headlessMode");
            resumeScrcpy = savedInstanceState.getBoolean("resumeScrcpy");
            screenHeight = savedInstanceState.getInt("screenHeight");
            screenWidth = savedInstanceState.getInt("screenWidth");
        }
        if (first_time) {
            scrcpy_main();
        } else {
            landscape = getResources().getConfiguration().orientation
                    != Configuration.ORIENTATION_PORTRAIT;
            Log.e("Scrcpy: ", "from onCreate");
            start_screen_copy_magic();
        }
        sensorManager = (SensorManager) this.getSystemService(SENSOR_SERVICE);
        Sensor proximity;
        proximity = sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY);
        sensorManager.registerListener(this, proximity, SensorManager.SENSOR_DELAY_NORMAL);

        if (savedInstanceState != null) {
            Log.i("Scrcpy", "outState: " + savedInstanceState.getBoolean("from_save_instance"));
        }
        // 从销毁状态恢复
        if (savedInstanceState == null || !savedInstanceState.getBoolean("from_save_instance", false)) {
            // 初次进入 app
            if (getIntent() != null && getIntent().getExtras() != null) {
                headlessMode = getIntent().getExtras().getBoolean(START_REMOTE, headlessMode);
            }
        }
        if (headlessMode && first_time) {
            getAttributes();
            connectScrcpyServer(PreUtils.get(this, Constant.CONTROL_REMOTE_ADDR, ""));
        }
        if (headlessMode) {
            View scrollView = findViewById(R.id.main_scroll_view);
            if (scrollView != null) {
                scrollView.setVisibility(View.INVISIBLE);
            }
            // The navigation dock is outside the scroll container, so hide it
            // explicitly in remote/headless launches as well.
            View navigationDock = findViewById(R.id.main_navigation_dock);
            if (navigationDock != null) {
                navigationDock.setVisibility(View.GONE);
            }
        }
        if (MirrorSessionNotification.isStopAction(getIntent())) {
            showMainView(true);
            first_time = true;
            setIntent(new Intent(this, MainActivity.class));
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backInvokedCallback = this::handleBackPressed;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, backInvokedCallback);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (MirrorSessionNotification.isStopAction(intent)) {
            showMainView(true);
            first_time = true;
            setIntent(new Intent(this, MainActivity.class));
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == MirrorSessionNotification.REQUEST_PERMISSION
                && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED
                && serviceBound && !first_time) {
            MirrorSessionNotification.show(this, serverAdr);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        Log.i("Scrcpy", "enter onSaveInstanceState");
        outState.putBoolean("from_save_instance", true);
        outState.putBoolean("first_time", first_time);
        outState.putBoolean("landscape", landscape);
        outState.putBoolean("headlessMode", headlessMode);  // 第二次进入时，intent会被重置，需要保存状态
        // 小窗模式、半屏模式切换避免恢复横竖屏，会导致黑屏（因为scrcpy恢复的resume只允许一次连接）
        // outState.putBoolean("resumeScrcpy", resumeScrcpy);
        outState.putInt("screenHeight", screenHeight);
        outState.putInt("screenWidth", screenWidth);
    }

    @SuppressLint("SourceLockedOrientationActivity")
    public void scrcpy_main() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            this.getWindow().setStatusBarColor(getColor(R.color.status_bar));
        } else {
            this.getWindow().setStatusBarColor(getResources().getColor(R.color.status_bar));
        }
        final View decorView = getWindow().getDecorView();
        decorView.setSystemUiVisibility(View.VISIBLE);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        landscape = false;  // 将模式重新置为 竖屏，模式不正确将导致连接黑屏
        setContentView(R.layout.activity_main);
        Util.applyStatusBarInset(findViewById(R.id.app_header), 80,
                findViewById(R.id.main_scroll_view));


        // find view by id
        ScrollView scrollView = findViewById(R.id.main_scroll_view);
        Button startButton = findViewById(R.id.button_start);
        Button qrPairingButton = findViewById(R.id.button_wireless_qr);
        if (qrPairingButton != null) {
            qrPairingButton.setOnClickListener(v -> {
                if (Build.VERSION.SDK_INT < 26) {
                    Toast.makeText(this, R.string.qr_requires_android_8, Toast.LENGTH_LONG).show();
                    return;
                }
                new WirelessQrPairingDialog(this, endpoint -> {
                    EditText hostEdit = findViewById(R.id.editText_server_host);
                    Button connectButton = findViewById(R.id.button_start);
                    if (hostEdit != null && connectButton != null) {
                        hostEdit.setText(endpoint);
                        connectButton.performClick();
                    }
                }).show();
            });
        }

        TextView btnMoreSettings = findViewById(R.id.btn_more_settings);
        LinearLayout layoutMoreSettings = findViewById(R.id.layout_more_settings);

        sendCommands = new SendCommands();

        Button devicesButton = findViewById(R.id.button_devices);
        if (devicesButton != null) devicesButton.setOnClickListener(v -> startActivity(new Intent(this, DeviceManagerActivity.class)));
        View navHome = findViewById(R.id.nav_home);
        View navDevices = findViewById(R.id.nav_devices);
        View navSettings = findViewById(R.id.nav_settings);
        if (navHome != null) navHome.setOnClickListener(v -> {
            ScrollView home = findViewById(R.id.main_scroll_view);
            if (home != null) home.smoothScrollTo(0, 0);
        });
        if (navDevices != null) navDevices.setOnClickListener(v ->
                startActivity(new Intent(this, DeviceManagerActivity.class)));
        if (navSettings != null) navSettings.setOnClickListener(v ->
                startActivity(new Intent(this, SettingActivity.class)));

        startButton.setOnClickListener(v -> {
            stopStatusMonitor();
            // 启动连接前先释放上一次的 USB/scrcpy 会话（停止服务、关闭 usbAdb、
            // 释放 7008 与 USB 设备），避免横屏/反复连接后授权丢失或 openDevice 失败
            cleanupUsbSessionForShell();
            getAttributes();
            SessionLog.i("Start clicked host=" + serverAdr
                    + " max=" + Math.max(screenHeight, screenWidth)
                    + " bitrate=" + videoBitrate
                    + " codec=" + videoCodec
                    + " encoder=" + videoEncoder
                    + " fps=" + videoFrameRate);
            if (UsbShellCompat.isUsbSelection(serverAdr)) {
                connectViaUsb();
            } else {
                connectScrcpyServer(serverAdr);
            }
        });
        Button rebootButton = findViewById(R.id.button_reboot);
        if (rebootButton != null) {
            rebootButton.setOnClickListener(v -> confirmRebootRemoteDevice());
        }
        Button powerOffButton = findViewById(R.id.button_power_off);
        if (powerOffButton != null) {
            powerOffButton.setOnClickListener(v -> confirmPowerOffRemoteDevice());
        }
        Button shareLogButton = findViewById(R.id.button_share_log);
        if (shareLogButton != null) {
            shareLogButton.setOnClickListener(v -> shareSessionLog());
        }
        Button adbTerminalButton = findViewById(R.id.button_adb_terminal);
        if (adbTerminalButton != null) {
            adbTerminalButton.setOnClickListener(v -> {
                EditText hostEdit = findViewById(R.id.editText_server_host);
                String currentHost = hostEdit == null ? "" : hostEdit.getText().toString().trim();
                AdbTerminalDialog dialog = new AdbTerminalDialog(this, currentHost, ipWithPort -> {
                    if (hostEdit != null && !TextUtils.isEmpty(ipWithPort)) {
                        hostEdit.setText(ipWithPort);
                    }
                });
                dialog.show();
            });
        }
        Button adbShellButton = findViewById(R.id.button_adb_shell);
        if (adbShellButton != null) {
            adbShellButton.setOnClickListener(v -> {
                // 进入 ADB 命令行前，必须彻底停止 scrcpy/USB 会话：
                // 关闭 usbAdb（释放 USB 设备与 7008 端口）、停止 scrcpy 服务、
                // 解绑服务并清除 resumeScrcpy。
                // 否则 USB 设备被旧会话占用，AdbShellActivity 会再次弹授权，
                // 且从命令行返回后 onResume/onStart 会自动恢复 scrcpy 画面。
                cleanupUsbSessionForShell();
                EditText hostEdit = findViewById(R.id.editText_server_host);
                String device = hostEdit == null ? "" : hostEdit.getText().toString().trim();
                Intent shellIntent = new Intent(this, AdbShellActivity.class);
                shellIntent.putExtra(AdbShellActivity.EXTRA_DEVICE, device);
                startActivity(shellIntent);
            });
        }
        btnMoreSettings.setOnClickListener(v -> {
            AutoTransition autoTransition = new AutoTransition();
            TransitionManager.beginDelayedTransition(scrollView, autoTransition);

            if (layoutMoreSettings.getVisibility() == View.GONE) {
                layoutMoreSettings.setVisibility(View.VISIBLE);
                btnMoreSettings.setText(R.string.collapse_settings);
            } else {
                layoutMoreSettings.setVisibility(View.GONE);
                btnMoreSettings.setText(R.string.more_settings);
            }
        });

        get_saved_preferences();
        applySavedDeviceSettings();

        EditText editText = findViewById(R.id.editText_server_host);

        findViewById(R.id.history_list).setOnClickListener(v -> {
            Log.i("Scrcpy", "focus true");
            editText.clearFocus();
            showListPopulWindow(editText);
        });

        editText.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus) {
                updateResolutionPreview();
            }
        });
        editText.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (statusMonitorActive) {
                    scheduleStatusCheck(800);
                }
            }
        });

        startStatusMonitor();
        if (getIntent() != null && getIntent().getBooleanExtra(DeviceManagerActivity.EXTRA_AUTO_CONNECT, false)) {
            getIntent().removeExtra(DeviceManagerActivity.EXTRA_AUTO_CONNECT);
            Button autoStart = findViewById(R.id.button_start);
            if (autoStart != null) autoStart.post(autoStart::performClick);
        }

        // 无头模式，实际上要隐藏掉所有控件，否则会被显示出 ip 地址
        if (headlessMode) {
            if (scrollView != null) {
                scrollView.setVisibility(View.INVISIBLE);
            }
        }
    }

    private void showListPopulWindow(EditText mEditText) {
        String[] history = getHistoryList();//要填充的数据
        if (history.length == 0) {  // 如果list为空，则使用本机填充一个
            history = new String[]{"127.0.0.1"};
        }
        // 第一项固定为 USB 连接入口，其余为历史 IP 记录
        // 若检测到 USB 设备，显示其在 adb devices 中的名称
        String usbLabel = getUsbAdbDeviceLabel();
        final List<String> items = new ArrayList<>();
        items.add(usbLabel != null ? usbLabel : getString(R.string.action_start_usb));
        items.addAll(Arrays.asList(history));

        final ListPopupWindow listPopupWindow;
        listPopupWindow = new ListPopupWindow(this);
        // 自定义列表项：设备名 + 右侧删除按钮
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this, R.layout.item_history_device, R.id.text_device, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View view = super.getView(position, convertView, parent);
                View deleteButton = view.findViewById(R.id.button_delete);
                if (position == 0) {
                    // USB 连接入口不允许删除
                    deleteButton.setVisibility(View.GONE);
                } else {
                    deleteButton.setVisibility(View.VISIBLE);
                    final String device = getItem(position);
                    deleteButton.setOnClickListener(v -> {
                        removeHistory(device);
                        remove(device);
                        notifyDataSetChanged();
                    });
                }
                return view;
            }
        };
        listPopupWindow.setAdapter(adapter);
        listPopupWindow.setAnchorView(mEditText);//以哪个控件为基准，在该处以mEditText为基准
        listPopupWindow.setModal(true);
        listPopupWindow.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);

        listPopupWindow.setOnItemClickListener(new AdapterView.OnItemClickListener() {//设置项点击监听
            @Override
            public void onItemClick(AdapterView<?> adapterView, View view, int i, long l) {
                listPopupWindow.dismiss();
                mEditText.setText(items.get(i));
                if (i == 0) {  // 选择了 USB 连接入口，仅填入设备，由用户点击启动/ADB命令按钮
                    // 触发一次状态刷新，检测 USB 设备在线状态
                    if (statusMonitorActive) {
                        scheduleStatusCheck(0);
                    } else {
                        startStatusMonitor();
                    }
                }
            }
        });
        listPopupWindow.show();
    }

    /**
     * 从历史连接记录中删除指定设备
     */
    private void removeHistory(String device) {
        String[] historyList = getHistoryList();
        JSONArray historyJson = new JSONArray();
        for (String item : historyList) {
            if (!item.equals(device)) {
                historyJson.put(item);
            }
        }
        PreUtils.put(context, Constant.HISTORY_LIST_KEY, historyJson.toString());
    }

    private void shareSessionLog() {
        java.io.File logFile = SessionLog.getFile();
        if (logFile == null || !logFile.exists() || logFile.length() == 0) {
            Toast.makeText(this, R.string.share_log_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        String subject = getString(R.string.share_log_subject, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE);
        Uri uri = Uri.parse("content://" + getPackageName() + ".log/session.log");
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, subject);
        // WhatsApp: solo riassunto ~400 caratteri. Il log intero è l'allegato.
        send.putExtra(Intent.EXTRA_TEXT, SessionLog.readPreview());
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newRawUri("scrcpy-session.log", uri));
        try {
            startActivity(Intent.createChooser(send, getString(R.string.action_share_log)));
        } catch (Exception e) {
            SessionLog.e("Share log failed", e);
            Toast.makeText(this, e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }


//    private void showDisplayWindow() {
//        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
//            if (!Settings.canDrawOverlays(this)) {
//                //启动Activity让用户授权
//                Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION);
//                startActivity(intent);
//                return;
//            }
//        }
//        Intent it = new Intent(this, FloatService.class);
//        it.putExtra("ip", serverAdr);
//        it.putExtra("w", screenWidth);
//        it.putExtra("h", screenHeight);
//        it.putExtra("b", videoBitrate);
//        startService(it);
//        finish();
//    }


    public void get_saved_preferences() {
        EditText editTextServerHost = findViewById(R.id.editText_server_host);
        Switch aSwitch0 = findViewById(R.id.switch0);
        Switch aSwitch1 = findViewById(R.id.switch1);
        Switch audioForwardSwitch = findViewById(R.id.switch_audio_enable);
        String historySpServerAdr = PreUtils.get(context, Constant.CONTROL_REMOTE_ADDR, "");
        if (TextUtils.isEmpty(historySpServerAdr)) {
            String[] historyList = getHistoryList();
            if (historyList.length > 0) {
                editTextServerHost.setText(historyList[0]);
            }
        } else {
            editTextServerHost.setText(historySpServerAdr);
        }
        // 若检测到 USB 设备，则默认预选 USB 连接（显示 adb devices 中的名称）
        String usbLabel = getUsbAdbDeviceLabel();
        if (usbLabel != null) {
            editTextServerHost.setText(usbLabel);
        }
        aSwitch0.setChecked(PreUtils.get(context, Constant.CONTROL_NO, false));
        aSwitch1.setChecked(PreUtils.get(context, Constant.CONTROL_NAV, false));
        audioForwardSwitch.setChecked(PreUtils.get(context, Constant.AUDIO_FORWARD, true));

        setSpinner(R.array.options_bitrate_keys, R.id.spinner_video_bitrate, Constant.PREFERENCE_SPINNER_BITRATE);
        setSpinner(R.array.options_codec_keys, R.id.spinner_video_codec, Constant.PREFERENCE_SPINNER_CODEC);
        setSpinner(R.array.options_fps_keys, R.id.spinner_video_fps, Constant.PREFERENCE_SPINNER_FPS);
        setSpinner(R.array.options_delay_keys, R.id.delay_control_spinner, Constant.PREFERENCE_SPINNER_DELAY);
        setupResolutionSpinner();

        EditText encoderEdit = findViewById(R.id.editText_video_encoder);
        encoderEdit.setText(PreUtils.get(context, Constant.PREFERENCE_VIDEO_ENCODER, ""));

        if (aSwitch0.isChecked()) {
            aSwitch1.setClickable(false);
            aSwitch1.setTextColor(Color.GRAY);
            // aSwitch1.setVisibility(View.GONE);
        }

        aSwitch0.setOnClickListener(v -> {
            if (aSwitch0.isChecked()) {
                aSwitch1.setClickable(false);
                aSwitch1.setTextColor(Color.GRAY);
                // aSwitch1.setVisibility(View.GONE);
            } else {
                aSwitch1.setClickable(true);
                aSwitch1.setTextColor(Color.WHITE);
                // aSwitch1.setVisibility(View.VISIBLE);
            }
        });
    }

    @SuppressLint("ClickableViewAccessibility")
    public void set_display_nd_touch() {
        DisplayMetrics metrics = new DisplayMetrics();
        if (ViewConfiguration.get(context).hasPermanentMenuKey()) {
            getWindowManager().getDefaultDisplay().getMetrics(metrics);
        } else {
            final Display display = getWindowManager().getDefaultDisplay();
            display.getRealMetrics(metrics);
        }
//        float this_dev_height = metrics.heightPixels;
//        float this_dev_width = metrics.widthPixels;

        if (linearLayout == null || surfaceView == null || scrcpy == null) {
            return;
        }
        float this_dev_height = linearLayout.getHeight();
        float this_dev_width = linearLayout.getWidth();
        if (PreUtils.get(context, Constant.CONTROL_NAV, false) &&
                !PreUtils.get(context, Constant.CONTROL_NO, false)) {
            if (landscape) {
                this_dev_width = this_dev_width - 96;
            } else {                                                 //100 is the height of nav bar but need multiples of 8.
                this_dev_height = this_dev_height - 96;
            }
        }
        int[] remote = scrcpy.getOrientedRemoteSize(landscape);
        int remoteW = remote[0];
        int remoteH = remote[1];
        if (remoteW <= 0 || remoteH <= 0 || this_dev_width <= 0 || this_dev_height <= 0) {
            if (!PreUtils.get(context, Constant.CONTROL_NO, false)) {
                surfaceView.setOnTouchListener((view, event) ->
                        scrcpy.touchevent(event, landscape, surfaceView.getWidth(), surfaceView.getHeight()));
            }
            return;
        }

        float scale = Math.min(this_dev_width / remoteW, this_dev_height / remoteH);
        int contentW = Math.round(remoteW * scale);
        int contentH = Math.round(remoteH * scale);
        int padH = Math.max(0, ((int) this_dev_width - contentW) / 2);
        int padV = Math.max(0, ((int) this_dev_height - contentH) / 2);
        linearLayout.setPadding(padH, padV, padH, padV);
        Log.i("Scrcpy", "Fit remote " + remoteW + "x" + remoteH
                + " into " + (int) this_dev_width + "x" + (int) this_dev_height
                + " content=" + contentW + "x" + contentH
                + " pad=" + padH + "," + padV);
        if (!PreUtils.get(context, Constant.CONTROL_NO, false)) {
            // Log.i("Screen", "setOnTouchListener: " + surfaceView.getWidth() + "x" + surfaceView.getHeight());
            surfaceView.setOnTouchListener((view, event) -> scrcpy.touchevent(event, landscape, surfaceView.getWidth(), surfaceView.getHeight()));
        }

        if (PreUtils.get(context, Constant.CONTROL_NAV, false) &&
                !PreUtils.get(context, Constant.CONTROL_NO, false)) {
            final View backButton = findViewById(R.id.back_button);
            final View homeButton = findViewById(R.id.home_button);
            final View appswitchButton = findViewById(R.id.appswitch_button);
            final View powerButton = findViewById(R.id.power_button);

            if (backButton != null) {
                backButton.setOnClickListener(v -> scrcpy.sendKeyevent(KeyEvent.KEYCODE_BACK));
            }
            if (homeButton != null) {
                homeButton.setOnClickListener(v -> scrcpy.sendKeyevent(KeyEvent.KEYCODE_HOME));
            }
            if (appswitchButton != null) {
                appswitchButton.setOnClickListener(v -> scrcpy.sendKeyevent(KeyEvent.KEYCODE_APP_SWITCH));
            }
            if (powerButton != null) {
                powerButton.setOnClickListener(v -> scrcpy.sendKeyevent(KeyEvent.KEYCODE_POWER));
            }
        }
    }

    private void setSpinner(final int textArrayOptionResId, final int textViewResId, final String preferenceId) {

        final Spinner spinner = findViewById(textViewResId);
        ArrayAdapter<CharSequence> arrayAdapter = ArrayAdapter.createFromResource(this, textArrayOptionResId, android.R.layout.simple_spinner_item);
        arrayAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(arrayAdapter);
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                PreUtils.put(context, preferenceId, position);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
                PreUtils.put(context, preferenceId, 0);
            }
        });
        int selection = PreUtils.get(context, preferenceId, 0);
        if (selection < arrayAdapter.getCount()) {
            spinner.setSelection(selection);
        } else {
            spinner.setSelection(0);
        }
    }

    private void setupResolutionSpinner() {
        final Spinner spinner = findViewById(R.id.spinner_video_resolution);
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                PreUtils.put(context, Constant.PREFERENCE_SPINNER_RESOLUTION, position);
                updateResolutionPreview();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
                PreUtils.put(context, Constant.PREFERENCE_SPINNER_RESOLUTION, 0);
            }
        });
        int selection = PreUtils.get(context, Constant.PREFERENCE_SPINNER_RESOLUTION, 0);
        if (selection < spinner.getCount()) {
            spinner.setSelection(selection);
        } else {
            spinner.setSelection(0);
        }
        updateResolutionPreview();
    }

    private void updateResolutionPreview() {
        TextView info = findViewById(R.id.text_resolution_info);
        Spinner spinner = findViewById(R.id.spinner_video_resolution);
        if (info == null || spinner == null) {
            return;
        }
        if (spinner.getSelectedItemPosition() != Constant.RESOLUTION_AUTO_INDEX) {
            info.setVisibility(View.GONE);
            return;
        }
        EditText editText = findViewById(R.id.editText_server_host);
        String remoteAdr = editText != null ? editText.getText().toString().trim() : "";
        if (TextUtils.isEmpty(remoteAdr)) {
            info.setText(R.string.resolution_auto_need_ip);
            info.setVisibility(View.VISIBLE);
            return;
        }
        info.setText(R.string.resolution_auto_detecting);
        info.setVisibility(View.VISIBLE);
        ThreadUtils.workPost(() -> {
            try {
                ResolutionHelper.AutoResolution autoResolution =
                        ResolutionHelper.computeAuto(context, remoteAdr);
                final String message = formatResolutionMessage(autoResolution, false);
                ThreadUtils.post(() -> {
                    if (!isFinishing()) {
                        updateResolutionInfoText(message);
                    }
                });
            } catch (Exception e) {
                Log.e("Scrcpy", "Resolution preview failed: " + e.getMessage());
                ThreadUtils.post(() -> {
                    if (!isFinishing()) {
                        info.setText(R.string.resolution_auto_failed);
                        info.setVisibility(View.VISIBLE);
                    }
                });
            }
        });
    }

    private void updateResolutionInfoText(String message) {
        TextView info = findViewById(R.id.text_resolution_info);
        if (info == null) {
            return;
        }
        if (TextUtils.isEmpty(message)) {
            info.setVisibility(View.GONE);
            return;
        }
        info.setText(message);
        info.setVisibility(View.VISIBLE);
    }

    private String formatResolutionMessage(ResolutionHelper.AutoResolution autoResolution, boolean activeStream) {
        if (autoResolution.limitSource == ResolutionHelper.LimitSource.LOCAL) {
            return getString(activeStream ? R.string.resolution_auto_stream_local : R.string.resolution_auto_local,
                    autoResolution.displayWidth, autoResolution.displayHeight);
        }
        return getString(activeStream ? R.string.resolution_auto_stream_remote : R.string.resolution_auto_remote,
                autoResolution.displayWidth, autoResolution.displayHeight);
    }

    private String formatActiveStreamResolutionMessage() {
        return formatResolutionMessage(
                new ResolutionHelper.AutoResolution(
                        Math.max(screenWidth, screenHeight),
                        screenWidth,
                        screenHeight,
                        ResolutionHelper.getLocalMaxDimension(context),
                        screenWidth,
                        screenHeight,
                        resolutionLimitSource),
                true);
    }

    private void getAttributes() {

        final EditText editTextServerHost = findViewById(R.id.editText_server_host);
        serverAdr = editTextServerHost.getText().toString();
        if (!TextUtils.isEmpty(serverAdr)) {
            serverAdr = serverAdr.trim();
        }
        // 不要把 USB 选择项当作 IP 地址持久化
        if (!TextUtils.isEmpty(serverAdr) && !UsbShellCompat.isUsbSelection(serverAdr)) {
            PreUtils.put(context, Constant.CONTROL_REMOTE_ADDR, serverAdr);
        }
        final Spinner videoResolutionSpinner = findViewById(R.id.spinner_video_resolution);
        final Spinner videoBitrateSpinner = findViewById(R.id.spinner_video_bitrate);
        final Spinner videoCodecSpinner = findViewById(R.id.spinner_video_codec);
        final Spinner videoFpsSpinner = findViewById(R.id.spinner_video_fps);
        final Spinner delayControlSpinner = findViewById(R.id.delay_control_spinner);
        final EditText encoderEdit = findViewById(R.id.editText_video_encoder);

        Switch a_Switch0 = findViewById(R.id.switch0);
        Switch a_Switch1 = findViewById(R.id.switch1);
        Switch audioEnableSwitch = findViewById(R.id.switch_audio_enable);
        PreUtils.put(context, Constant.CONTROL_NO, a_Switch0.isChecked());
        PreUtils.put(context, Constant.CONTROL_NAV, a_Switch1.isChecked());
        PreUtils.put(context, Constant.AUDIO_FORWARD, audioEnableSwitch.isChecked());

        String resolutionValue = getResources().getStringArray(R.array.options_resolution_values)[videoResolutionSpinner.getSelectedItemPosition()];
        autoResolutionEnabled = videoResolutionSpinner.getSelectedItemPosition() == Constant.RESOLUTION_AUTO_INDEX
                || "0".equals(resolutionValue) || "auto".equalsIgnoreCase(resolutionValue);
        resolutionLimitSource = null;
        if (autoResolutionEnabled) {
            screenHeight = 0;
            screenWidth = 0;
        } else if (resolutionValue.contains("x")) {
            final String[] videoResolutions = resolutionValue.split("x");
            screenHeight = Integer.parseInt(videoResolutions[0]);
            screenWidth = Integer.parseInt(videoResolutions[1]);
        } else {
            int maxSize = Integer.parseInt(resolutionValue);
            screenHeight = maxSize;
            screenWidth = maxSize;
        }
        videoBitrate = getResources().getIntArray(R.array.options_bitrate_values)[videoBitrateSpinner.getSelectedItemPosition()];
        videoCodec = getResources().getStringArray(R.array.options_codec_values)[videoCodecSpinner.getSelectedItemPosition()];
        videoFrameRate = getResources().getIntArray(R.array.options_fps_values)[videoFpsSpinner.getSelectedItemPosition()];
        delayControl = getResources().getIntArray(R.array.options_delay_values)[delayControlSpinner.getSelectedItemPosition()];
        videoEncoder = encoderEdit.getText() == null ? "" : encoderEdit.getText().toString().trim();
        PreUtils.put(context, Constant.PREFERENCE_VIDEO_ENCODER, videoEncoder);

        pendingDeviceSettings = buildDeviceSettings();
        String selectedId = getIntent() == null ? "" : getIntent().getStringExtra(DeviceManagerActivity.EXTRA_DEVICE_ID);
        if (!TextUtils.isEmpty(selectedId)) SavedDeviceStore.updateSettings(context, selectedId, pendingDeviceSettings);

        // Record both the selected UI values and the final values passed to the server.
        SessionLog.i("Applied config resolution=" + resolutionValue
                + " auto=" + autoResolutionEnabled
                + " maxSize=" + Math.max(screenHeight, screenWidth)
                + " bitrate=" + videoBitrate
                + " codec=" + videoCodec
                + " fps=" + videoFrameRate
                + " delay=" + delayControl
                + " encoder=" + (TextUtils.isEmpty(videoEncoder) ? "<default>" : videoEncoder)
                + " audio=" + audioEnableSwitch.isChecked());
    }

    private String[] getHistoryList() {
        String historyList = PreUtils.get(context, Constant.HISTORY_LIST_KEY, "");
        if (TextUtils.isEmpty(historyList)) {
            return new String[]{};
        }
        try {
            JSONArray historyJson = new JSONArray(historyList);
            String[] retList = new String[historyJson.length()];
            for (int i = 0; i < historyJson.length(); i++) {
                retList[i] = historyJson.get(i).toString();
            }
            return retList;
        } catch (Exception e) {
            e.printStackTrace();
        }
        return new String[]{};
    }

    /**
     * 保存设备历史连接记录
     */
    private boolean saveHistory(String device) {
        if (headlessMode) {
            // 无头模式不保存记录
            return false;
        }
        JSONArray historyJson = new JSONArray();
        String[] historyList = getHistoryList();
        if (historyList.length == 0) {
            historyJson.put(device);
        } else {
            try {
                historyJson.put(0, device);
            } catch (JSONException e) {
                e.printStackTrace();
            }
            // 最多记录 30 个
            int count = Math.min(historyList.length, 30);
            for (int i = 0; i < count; i++) {
                if (!historyList[i].equals(device)) {
                    historyJson.put(historyList[i]);
                }
            }
        }
        try {
            return PreUtils.put(context, Constant.HISTORY_LIST_KEY, historyJson.toString());
        } catch (Exception e) {
            e.printStackTrace();
        }
        return false;
    }

    private void swapDimensions() {
        int temp = screenHeight;
        screenHeight = screenWidth;
        screenWidth = temp;
    }

    private void syncLandscapeFromConfiguration() {
        landscape = getResources().getConfiguration().orientation
                != Configuration.ORIENTATION_PORTRAIT;
    }

    @SuppressLint("SourceLockedOrientationActivity")
    private void applyClientOrientationFromRemote() {
        if (scrcpy == null) {
            return;
        }
        int[] remote = scrcpy.getOrientedRemoteSize(landscape);
        if (remote[0] <= 0 || remote[1] <= 0) {
            return;
        }
        boolean remoteLandscape = remote[0] > remote[1];
        landscape = remoteLandscape;
        result_of_Rotation = true;
        Log.i("Scrcpy", "Client orientation from remote " + remote[0] + "x" + remote[1]
                + " landscape=" + remoteLandscape);
        if (remoteLandscape) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        } else {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
        }
    }

    private void applyMirrorImmersiveMode() {
        final View decorView = getWindow().getDecorView();
        decorView.setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    private void refreshMirrorLayout() {
        if (linearLayout == null || scrcpy == null) {
            return;
        }
        linearLayout.setPadding(0, 0, 0, 0);
        linearLayout.post(() -> {
            if (serviceBound && scrcpy != null) {
                set_display_nd_touch();
                if (surfaceView != null) {
                    Surface currentSurface = surfaceView.getHolder().getSurface();
                    if (isSurfaceReady(currentSurface)) {
                        surface = currentSurface;
                        scrcpy.setParms(surface, screenWidth, screenHeight);
                    }
                }
            }
        });
    }

    private void setMirrorContentView() {
        Configuration overrideConfig = new Configuration(getResources().getConfiguration());
        overrideConfig.orientation = landscape
                ? Configuration.ORIENTATION_LANDSCAPE
                : Configuration.ORIENTATION_PORTRAIT;
        View root = LayoutInflater.from(createConfigurationContext(overrideConfig))
                .inflate(R.layout.surface, null);
        setContentView(root);
    }

    private void setupNavBar() {
        final LinearLayout nav_bar = findViewById(R.id.nav_button_bar);
        if (nav_bar == null) {
            return;
        }
        if (PreUtils.get(context, Constant.CONTROL_NAV, false) &&
                !PreUtils.get(context, Constant.CONTROL_NO, false)) {
            nav_bar.setVisibility(LinearLayout.VISIBLE);
        } else {
            nav_bar.setVisibility(LinearLayout.GONE);
        }
    }

    private void bindMirrorSurfaceHolder() {
        surfaceView = findViewById(R.id.decoder_surface);
        if (surfaceView == null) {
            return;
        }
        if (surfaceCallback != null) {
            surfaceView.getHolder().removeCallback(surfaceCallback);
        }
        surfaceCallback = new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                surface = holder.getSurface();
                // 仅在用户主动发起连接（first_time）且服务未绑定时启动服务。
                // 横屏旋转/退出后 surface 重建时（first_time=false）不重启服务，
                // 否则会误启动 scrcpy 会话，导致与下次连接冲突。
                if (!serviceBound && first_time) {
                    start_Scrcpy_service();
                } else if (scrcpy != null && isSurfaceReady(surface)) {
                    scrcpy.setParms(surface, screenWidth, screenHeight);
                    refreshMirrorLayout();
                }
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                surface = holder.getSurface();
                if (serviceBound && scrcpy != null && isSurfaceReady(surface)) {
                    scrcpy.setParms(surface, screenWidth, screenHeight);
                    refreshMirrorLayout();
                }
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                surface = null;
            }
        };
        surfaceView.getHolder().addCallback(surfaceCallback);
    }

    private void setupMirrorContentView() {
        syncLandscapeFromConfiguration();
        setMirrorContentView();
        applyMirrorImmersiveMode();
        bindMirrorSurfaceHolder();
        setupNavBar();
        linearLayout = findViewById(R.id.container1);
        setupMirrorExitControls();
    }

    private void setupMirrorExitControls() {
        View handle = findViewById(R.id.mirror_exit_handle);
        View exit = findViewById(R.id.mirror_exit_action);
        if (handle == null) return;
        if (exit != null) exit.setVisibility(View.GONE);
        handle.setContentDescription(getString(R.string.mirror_exit_menu));
        handle.setOnClickListener(v -> {
            PopupMenu menu = new PopupMenu(MainActivity.this, handle);
            menu.getMenu().add(0, 1, 0, R.string.mirror_keyboard)
                    .setOnMenuItemClickListener(item -> {
                        showRemoteInputDialog(false);
                        return true;
                    });
            menu.getMenu().add(0, 2, 1, R.string.mirror_enter_pin)
                    .setOnMenuItemClickListener(item -> {
                        showRemoteInputDialog(true);
                        return true;
                    });
            menu.getMenu().add(0, 3, 2, R.string.mirror_notification_stop)
                    .setOnMenuItemClickListener(item -> {
                        showMainView(true);
                        first_time = true;
                        return true;
                    });
            menu.show();
        });
    }

    /**
     * Opens the Moto's local IME. Text is sent only after explicit confirmation;
     * the temporary field is never persisted or written to diagnostics.
     */
    private void showRemoteInputDialog(boolean pinMode) {
        Scrcpy activeScrcpy = scrcpy;
        if (!serviceBound || activeScrcpy == null
                || (!activeScrcpy.check_socket_connection() && !EngineManager.isOfficialSelected(this))) {
            Toast.makeText(this, R.string.mirror_keyboard_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }

        EditText input = new EditText(this);
        input.setInputType(pinMode
                ? InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setSingleLine(pinMode);
        input.setMaxLines(pinMode ? 1 : 4);
        input.setSelectAllOnFocus(false);
        input.setHint(pinMode ? R.string.mirror_pin_hint : R.string.mirror_keyboard_hint);
        input.setPadding(24, 16, 24, 16);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(pinMode ? R.string.mirror_pin_title : R.string.mirror_keyboard_title)
                .setView(input)
                .setNegativeButton(R.string.cancel, (d, which) -> input.setText(""))
                .setPositiveButton(R.string.mirror_keyboard_send, null)
                .create();
        dialog.setOnShowListener(ignored -> {
            if (dialog.getWindow() != null) {
                dialog.getWindow().setSoftInputMode(
                        WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            }
            input.requestFocus();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String value = input.getText().toString();
                if (value.isEmpty()) {
                    input.setError(getString(R.string.mirror_keyboard_empty));
                    return;
                }
                if (value.length() > 2048) {
                    input.setError(getString(R.string.mirror_text_too_long));
                    return;
                }
                if (pinMode && !value.matches("[0-9]{4,16}")) {
                    input.setError(getString(R.string.mirror_pin_invalid));
                    return;
                }
                Scrcpy current = scrcpy;
                if (!serviceBound || current == null || !current.sendText(value)) {
                    Toast.makeText(MainActivity.this, R.string.mirror_keyboard_send_failed,
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                input.setText("");
                dialog.dismiss();
            });
        });
        dialog.show();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (!first_time && serviceBound) {
            result_of_Rotation = true;
            setupMirrorContentView();
        }
    }

    private boolean isSurfaceReady(Surface displaySurface) {
        if (displaySurface == null) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return displaySurface.isValid();
        }
        return true;
    }

    @SuppressLint("ClickableViewAccessibility")
    private void start_screen_copy_magic() {
        stopStatusMonitor();
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
        setupMirrorContentView();
    }

    private void start_Scrcpy_service() {
        Intent intent = new Intent(this, Scrcpy.class);
        startService(intent);
        serviceBinding = bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE);
    }

    @Override
    public void loadNewRotation() {
        ThreadUtils.post(() -> {
            result_of_Rotation = true;
            applyClientOrientationFromRemote();
            refreshMirrorLayout();
        });
    }

    @Override
    public void errorDisconnect() {
        // 必须退出
        // 退出重连
        Dialog.displayDialog(this, getString(R.string.disconnect),
                getString(R.string.disconnect_ask), () -> {
                    if (serviceBound) {
                        showMainView();
                        first_time = true;
                    } else {
                        MainActivity.this.finish();
                    }
                }, false);
    }

    @Override
    protected void onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backInvokedCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backInvokedCallback);
            backInvokedCallback = null;
        }
        if (isFinishing()) {
            if (scrcpy != null) {
                scrcpy.StopService();
                scrcpy = null;
            } else if (serviceBinding) {
                stopService(new Intent(this, Scrcpy.class));
            }
            if (serviceBinding || serviceBound) {
                try { unbindService(serviceConnection); } catch (Exception ignored) { }
                serviceBinding = false;
                serviceBound = false;
            }
        }
        super.onDestroy();
        if (usbAdb != null) {
            usbAdb.close();
            usbAdb = null;
        }
        try {
            unregisterReceiver(usbPermissionReceiver);
        } catch (Exception e) {
            // Receiver may not be registered.
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (resumeScrcpy && !isChangingConfigurations()) {
            // 返回到主页面，属于用户主动断开场景（旋转屏幕时不断开）
            showMainView(true);
            first_time = true;
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        Log.d("Scrcpy", "onStart: " + serviceBound);
        if (resumeScrcpy) {
            if (!serviceBound) {
                resumeScrcpy = false;
                connectScrcpyServer(PreUtils.get(context, Constant.CONTROL_REMOTE_ADDR, ""));
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        Log.d("Scrcpy", "onPause: " + serviceBound);
        try {
            // 页面不在前台时注销 USB 授权广播，避免 AdbShellActivity 的授权
            // 请求结果被本页面也接收，导致 scrcpy 与 adb 命令行同时启动
            unregisterReceiver(usbPermissionReceiver);
        } catch (Exception ignored) {
        }
        if (first_time) {
            stopStatusMonitor();
        }
        if (serviceBound && scrcpy != null) {
            scrcpy.pause();
            resumeScrcpy = true;
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    @Override
    protected void onResume() {
        super.onResume();
        if (PreUtils.get(this, "keep_screen_on", false)) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(usbPermissionReceiver, new IntentFilter(ACTION_USB_PERMISSION),
                        Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(usbPermissionReceiver, new IntentFilter(ACTION_USB_PERMISSION));
            }
        } catch (Exception ignored) {
        }
        if (first_time) {
            startStatusMonitor();
        }
        if (!first_time && !result_of_Rotation) {
            final View decorView = getWindow().getDecorView();
            decorView.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            if (serviceBound) {
                if (surfaceView != null) {
                    Surface currentSurface = surfaceView.getHolder().getSurface();
                    if (isSurfaceReady(currentSurface)) {
                        surface = currentSurface;
                        scrcpy.setParms(surface, screenWidth, screenHeight);
                    }
                }
                scrcpy.resume();
            }
        }
        if (resumeScrcpy && !result_of_Rotation && scrcpy != null) {
            scrcpy.resume();
        }
        resumeScrcpy = false;  // 两处都要resumeScrcpy设置为false
        result_of_Rotation = false;
    }

    @SuppressLint("GestureBackNavigation")
    @Override
    public void onBackPressed() {
        handleBackPressed();
    }

    private void handleBackPressed() {
        if (timestamp == 0) {
            if (serviceBound || serviceBinding) {
                timestamp = SystemClock.uptimeMillis();
                Toast.makeText(context, "Press again to exit", Toast.LENGTH_SHORT).show();
            } else {
                finish();
            }
        } else {
            long now = SystemClock.uptimeMillis();
            if (now < timestamp + 2000) {
                timestamp = 0;
                if (serviceBound || serviceBinding) {
                    showMainView(true);
                    first_time = true;
                } else {
                    finish();
                }
            }
            timestamp = 0;
        }
    }

    @Override
    public void onSensorChanged(SensorEvent sensorEvent) {
        if (sensorEvent.sensor.getType() == Sensor.TYPE_PROXIMITY) {
            if (sensorEvent.values[0] == 0) {
                if (serviceBound) {
                    // 该事件会使远程手机 按下电源键，触发方式：按住距离传感器，然后点击屏幕即可锁屏
                    // 发送横竖屏会导致抬起事件无效
                    // scrcpy.sendKeyevent(28);
                }
            } else {
                if (serviceBound) {
                    // 发送横竖屏会导致抬起事件无效
                    // scrcpy.sendKeyevent(29);
                }
            }
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int i) {

    }

    private void confirmRebootRemoteDevice() {
        getAttributes();
        if (TextUtils.isEmpty(serverAdr)) {
            Toast.makeText(context, "Server Address Empty", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] serverInfo = Util.getServerHostAndPort(serverAdr);
        String device = serverInfo[0] + ":" + serverInfo[1];
        Dialog.displayDialog(this,
                getString(R.string.reboot_title),
                getString(R.string.reboot_ask, device),
                () -> rebootRemoteDevice(device),
                () -> {
                });
    }

    private void rebootRemoteDevice(String device) {
        Progress.showDialog(MainActivity.this, getString(R.string.reboot_wait));
        ThreadUtils.workPost(() -> {
            AdbHelper.adbCmd(App.mContext, "connect", device);
            String result = AdbHelper.adbCmd(App.mContext, "-s", device, "reboot");
            SessionLog.i("ADB reboot device=" + device + " result=" + result);
            ThreadUtils.post(() -> {
                Progress.closeDialog();
                if (MainActivity.this.isFinishing()) {
                    return;
                }
                Toast.makeText(context, getString(R.string.reboot_sent, device), Toast.LENGTH_SHORT).show();
                startStatusMonitor();
            });
        });
    }

    private void confirmPowerOffRemoteDevice() {
        getAttributes();
        if (TextUtils.isEmpty(serverAdr)) {
            Toast.makeText(context, "Server Address Empty", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] serverInfo = Util.getServerHostAndPort(serverAdr);
        String device = serverInfo[0] + ":" + serverInfo[1];
        Dialog.displayDialog(this,
                getString(R.string.power_off_title),
                getString(R.string.power_off_ask, device),
                () -> powerOffRemoteDevice(device),
                () -> {
                });
    }

    private void powerOffRemoteDevice(String device) {
        Progress.showDialog(MainActivity.this, getString(R.string.power_off_wait));
        ThreadUtils.workPost(() -> {
            AdbHelper.adbCmd(App.mContext, "connect", device);
            String result = AdbHelper.adbCmd(App.mContext, "-s", device, "reboot", "-p");
            SessionLog.i("ADB power off device=" + device + " result=" + result);
            ThreadUtils.post(() -> {
                Progress.closeDialog();
                if (MainActivity.this.isFinishing()) {
                    return;
                }
                Toast.makeText(context, getString(R.string.power_off_sent, device), Toast.LENGTH_SHORT).show();
                startStatusMonitor();
            });
        });
    }

    private void connectScrcpyServer(String serverAdr) {
        if (!TextUtils.isEmpty(serverAdr)) {
            saveHistory(serverAdr);  // 保存到历史记录
            String[] serverInfo = Util.getServerHostAndPort(serverAdr);
            String serverHost = serverInfo[0];
            int serverPort = Integer.parseInt(serverInfo[1]);
            int localForwardPort = Scrcpy.LOCAL_FORWART_PORT;
            this.serverAdr = serverAdr;

            if (EngineManager.isOfficialSelected(this)) {
                Progress.showDialog(MainActivity.this, getString(R.string.please_wait));
                ThreadUtils.workPost(() -> {
                    boolean online = AdbHelper.isDeviceOnline(App.mContext, serverHost, serverPort);
                    if (online && autoResolutionEnabled) {
                        ResolutionHelper.AutoResolution autoResolution =
                                ResolutionHelper.computeAuto(context, serverAdr);
                        screenWidth = autoResolution.displayWidth;
                        screenHeight = autoResolution.displayHeight;
                        resolutionLimitSource = autoResolution.limitSource;
                        ThreadUtils.post(() -> updateResolutionInfoText(
                                formatResolutionMessage(autoResolution, false)));
                    }
                    ThreadUtils.post(() -> {
                        Progress.closeDialog();
                        if (!online) {
                            Toast.makeText(context, R.string.network_adb_connection_failed,
                                    Toast.LENGTH_LONG).show();
                            startStatusMonitor();
                            connectExitExt();
                            return;
                        }
                        SessionLog.i("Starting Genymobile engine " + EngineManager.selectedOfficialTag(this)
                                + " device=" + serverHost + ":" + serverPort);
                        start_screen_copy_magic();
                    });
                });
                return;
            }

            Progress.showDialog(MainActivity.this, getString(R.string.please_wait));
            ThreadUtils.workPost(() -> {
                AdbHelper.writeAssetsJarServer(App.mContext);
                if (autoResolutionEnabled) {
                    ResolutionHelper.AutoResolution autoResolution =
                            ResolutionHelper.computeAuto(context, serverAdr);
                    screenWidth = autoResolution.displayWidth;
                    screenHeight = autoResolution.displayHeight;
                    resolutionLimitSource = autoResolution.limitSource;
                    final String resolutionMessage = formatResolutionMessage(autoResolution, false);
                    ThreadUtils.post(() -> updateResolutionInfoText(resolutionMessage));
                }
                Options options = new Options();
                options.setIp(Scrcpy.LOCAL_IP);
                options.setMaxSize(Math.max(screenHeight, screenWidth));
                options.setBitRate(videoBitrate);
                options.setTunnelForward(true);
                options.setEnableAudioForward(PreUtils.get(context, Constant.AUDIO_FORWARD, true));
                options.setVideoCodec(videoCodec);
                options.setVideoEncoder(videoEncoder);
                options.setFrameRate(videoFrameRate);
                SendCommands.CmdStatus sendStatus = sendCommands.SendAdbCommands(context, serverHost,
                        serverPort,
                        localForwardPort,
                        options);
                if (sendStatus == SendCommands.CmdStatus.SUCCESS) {
                    ThreadUtils.post(() -> {
                        if (!MainActivity.this.isFinishing()) {
                            // 进入主线程
                            Log.e("Scrcpy: ", "from startButton");
                            start_screen_copy_magic();
                        }
                    });
                } else {
                    ThreadUtils.post(() -> {
                        Progress.closeDialog();
                        Toast.makeText(context, "Network OR ADB connection failed", Toast.LENGTH_SHORT).show();
                        startStatusMonitor();
                        connectExitExt();
                    });
                }
            });
        } else {
            Toast.makeText(context, "Server Address Empty", Toast.LENGTH_SHORT).show();
            startStatusMonitor();
            connectExitExt();
        }
    }

    private void startStatusMonitor() {
        if (headlessMode || isFinishing()) {
            return;
        }
        View led = findViewById(R.id.status_led);
        if (led == null) {
            return;
        }
        statusMonitorActive = true;
        scheduleStatusCheck(0);
    }

    private void stopStatusMonitor() {
        statusMonitorActive = false;
        statusCheckGeneration++;
    }

    private void scheduleStatusCheck(long delayMs) {
        final int gen = ++statusCheckGeneration;
        ThreadUtils.postDelayed(() -> {
            if (!statusMonitorActive || gen != statusCheckGeneration) {
                return;
            }
            EditText hostEdit = findViewById(R.id.editText_server_host);
            final String hostText = hostEdit != null ? hostEdit.getText().toString().trim() : "";
            ThreadUtils.execute(() -> {
                boolean online = false;
                if (!TextUtils.isEmpty(hostText)) {
                    if (UsbShellCompat.isUsbSelection(hostText)) {
                        online = isUsbDeviceOnline();
                    } else {
                        String[] serverInfo = Util.getServerHostAndPort(hostText);
                        try {
                            int port = Integer.parseInt(serverInfo[1]);
                            online = AdbHelper.isDeviceOnline(App.mContext, serverInfo[0], port);
                        } catch (NumberFormatException ignored) {
                            online = false;
                        }
                    }
                }
                final boolean onlineNow = online;
                ThreadUtils.post(() -> {
                    if (!statusMonitorActive || gen != statusCheckGeneration) {
                        return;
                    }
                    applyStatusLed(onlineNow);
                    scheduleStatusCheck(4000);
                });
            });
        }, delayMs);
    }

    /**
     * A USB device is considered online when it is attached, exposes an ADB
     * interface and has been granted USB access permission.
     */
    private boolean isUsbDeviceOnline() {
        if (usbManager == null) {
            usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        }
        UsbDevice device = UsbAdb.findAdbDevice(usbManager);
        if (device == null || AdbConnection.findAdbInterface(device) == null) {
            return false;
        }
        return usbManager.hasPermission(device);
    }

    /**
     * 进入 ADB 命令行前，彻底停止 scrcpy/USB 会话。
     * <p>
     * 1. 先停止 scrcpy 服务（停止视频流），再关闭 usbAdb：释放 USB 设备
     *    连接与 7008 端口（bridge）。若先关 USB 连接，readerThread 阻塞在
     *    bulkTransfer 时强制中断会导致设备重新枚举，授权丢失；
     * 2. 解绑服务并清除 resumeScrcpy，防止从命令行页面返回后
     *    onResume/onStart 自动恢复远程画面。
     */
    private void cleanupUsbSessionForShell() {
        if (scrcpy != null) {
            try {
                scrcpy.StopService();
            } catch (Exception e) {
                Log.e("Scrcpy", "stop scrcpy failed", e);
            }
            scrcpy = null;
        }
        if (usbAdb != null) {
            try {
                usbAdb.close();
            } catch (Exception e) {
                Log.e("Scrcpy", "close usbAdb failed", e);
            }
            usbAdb = null;
        }
        try {
            unbindService(serviceConnection);
        } catch (Exception e) {
            // 可能未绑定，忽略
        }
        serviceBound = false;
        resumeScrcpy = false;
    }

    private void applyStatusLed(boolean online) {
        View led = findViewById(R.id.status_led);
        TextView label = findViewById(R.id.status_led_label);
        if (led == null) {
            return;
        }
        int color = getResources().getColor(online ? R.color.status_online : R.color.status_offline);
        Drawable background = led.getBackground();
        if (background instanceof GradientDrawable) {
            ((GradientDrawable) background.mutate()).setColor(color);
        } else if (background != null) {
            background.mutate().setColorFilter(color, android.graphics.PorterDuff.Mode.SRC_ATOP);
        } else {
            led.setBackgroundColor(color);
        }
        if (label != null) {
            label.setText(online ? R.string.status_online : R.string.status_offline);
            label.setTextColor(color);
        }
    }

    private String getUsbAdbDeviceLabel() {
        if (usbManager == null) {
            usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        }
        UsbDevice device = UsbAdb.findAdbDevice(usbManager);
        if (device == null || AdbConnection.findAdbInterface(device) == null) {
            return null;
        }
        return UsbShellCompat.USB_PREFIX + usbDeviceName(device);
    }

    private String usbDeviceName(UsbDevice device) {
        // Prefer the serial number so it matches `adb devices`; fall back to the
        // product name (serial needs USB permission on newer Android versions).
        try {
            if (usbManager.hasPermission(device)) {
                String serial = device.getSerialNumber();
                if (!TextUtils.isEmpty(serial)) {
                    return serial;
                }
            }
        } catch (Exception ignore) {
            // Serial not accessible without permission.
        }
        String product = device.getProductName();
        if (!TextUtils.isEmpty(product)) {
            return product;
        }
        String name = device.getDeviceName();
        return TextUtils.isEmpty(name) ? "device" : name;
    }

    private void connectViaUsb() {
        if (usbManager == null) {
            usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        }
        UsbDevice device = UsbAdb.findAdbDevice(usbManager);
        if (device == null) {
            Toast.makeText(context, R.string.usb_no_device, Toast.LENGTH_LONG).show();
            return;
        }
        if (AdbConnection.findAdbInterface(device) == null) {
            Toast.makeText(context, R.string.usb_no_adb_interface, Toast.LENGTH_LONG).show();
            return;
        }
        if (usbManager.hasPermission(device)) {
            startUsbConnect(device);
        } else {
            int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    ? PendingIntent.FLAG_MUTABLE : 0;
            PendingIntent permissionIntent = PendingIntent.getBroadcast(this, 0,
                    new Intent(ACTION_USB_PERMISSION), flags);
            usbManager.requestPermission(device, permissionIntent);
        }
    }

    private void startUsbConnect(UsbDevice device) {
        if (!Progress.isShowing()) {
            Progress.showDialog(MainActivity.this, getString(R.string.please_wait));
        }
        ThreadUtils.workPost(() -> {
            UsbAdb adb = null;
            try {
                // 先释放上一次的 USB 会话（释放 7008 监听端口和 USB 设备），再建立新连接
                if (usbAdb != null) {
                    usbAdb.close();
                    usbAdb = null;
                }
                // 移除 adb server 中的端口转发（tcp:7008 → tcp:7007）。
                // WiFi（IP）连接时会在 adb server 内创建该 forward 并持续监听 7008，
                // 若不移除，USB 连接的 AdbForwardBridge 绑定 7008 会报
                // "bind failed: address already in use"。
                try {
                    AdbHelper.adbCmd(App.mContext, "forward", "--remove-all");
                } catch (Exception ignored) {
                }
                AdbHelper.writeAssetsJarServer(App.mContext);
                File jar = AdbHelper.getServerJarFile(context);
                adb = UsbAdb.connect(context, usbManager, device);
                adb.startServerAndForward(jar, Scrcpy.LOCAL_FORWART_PORT, Scrcpy.LOCAL_IP,
                        videoBitrate, Math.max(screenHeight, screenWidth),
                        PreUtils.get(context, Constant.AUDIO_FORWARD, true));
                usbAdb = adb;
                adb = null;  // 所有权已转移给 usbAdb，防止 catch 误关
                ThreadUtils.post(() -> {
                    if (!MainActivity.this.isFinishing()) {
                        Log.e("Scrcpy: ", "from USB connect");
                        start_screen_copy_magic();
                    } else {
                        // activity 已销毁，立即释放连接，避免监听端口泄漏
                        if (usbAdb != null) {
                            usbAdb.close();
                            usbAdb = null;
                        }
                    }
                });
            } catch (Exception e) {
                Log.e("Scrcpy", "USB connect failed", e);
                final String message = e.getMessage();
                // 失败时释放已建立的 bridge/connection，防止 7008 端口被占用
                if (adb != null) {
                    adb.close();
                }
                ThreadUtils.post(() -> {
                    Progress.closeDialog();
                    Toast.makeText(context,
                            getString(R.string.usb_connect_failed) + " " + message,
                            Toast.LENGTH_LONG).show();
                    connectExitExt();
                });
            }
        });
    }


    private org.json.JSONObject buildDeviceSettings() {
        org.json.JSONObject o = new org.json.JSONObject();
        try {
            o.put("resolution", ((Spinner)findViewById(R.id.spinner_video_resolution)).getSelectedItemPosition());
            o.put("bitrate", ((Spinner)findViewById(R.id.spinner_video_bitrate)).getSelectedItemPosition());
            o.put("codec", ((Spinner)findViewById(R.id.spinner_video_codec)).getSelectedItemPosition());
            o.put("fps", ((Spinner)findViewById(R.id.spinner_video_fps)).getSelectedItemPosition());
            o.put("delay", ((Spinner)findViewById(R.id.delay_control_spinner)).getSelectedItemPosition());
            o.put("encoder", ((EditText)findViewById(R.id.editText_video_encoder)).getText().toString());
            o.put("view_only", ((Switch)findViewById(R.id.switch0)).isChecked());
            o.put("nav_button", ((Switch)findViewById(R.id.switch1)).isChecked());
            o.put("audio", ((Switch)findViewById(R.id.switch_audio_enable)).isChecked());
        } catch (Exception e) { Log.w("KiwaMirror", "Could not read device settings", e); }
        return o;
    }

    private void applySavedDeviceSettings() {
        Intent i=getIntent(); if(i==null)return;
        String id=i.getStringExtra(DeviceManagerActivity.EXTRA_DEVICE_ID); if(TextUtils.isEmpty(id))return;
        org.json.JSONObject d=SavedDeviceStore.find(this,id); if(d==null)return;
        EditText host=findViewById(R.id.editText_server_host); if(host!=null)host.setText(id);
        org.json.JSONObject s=d.optJSONObject("settings"); if(s==null)return;
        selectSavedSpinner(R.id.spinner_video_resolution,s.optInt("resolution",0));
        selectSavedSpinner(R.id.spinner_video_bitrate,s.optInt("bitrate",0));
        selectSavedSpinner(R.id.spinner_video_codec,s.optInt("codec",0));
        selectSavedSpinner(R.id.spinner_video_fps,s.optInt("fps",0));
        selectSavedSpinner(R.id.delay_control_spinner,s.optInt("delay",0));
        EditText encoder=findViewById(R.id.editText_video_encoder);if(encoder!=null)encoder.setText(s.optString("encoder",""));
        Switch viewOnly=findViewById(R.id.switch0),nav=findViewById(R.id.switch1),audio=findViewById(R.id.switch_audio_enable);
        if(viewOnly!=null)viewOnly.setChecked(s.optBoolean("view_only",false));
        if(nav!=null)nav.setChecked(s.optBoolean("nav_button",false));
        if(audio!=null)audio.setChecked(s.optBoolean("audio",true));
        LinearLayout more=findViewById(R.id.layout_more_settings);TextView moreButton=findViewById(R.id.btn_more_settings);
        if(more!=null&&moreButton!=null&&(!s.optString("encoder","").isEmpty()||s.optInt("codec",0)!=0||s.optInt("fps",0)!=0)){
            more.setVisibility(View.VISIBLE);moreButton.setText(R.string.collapse_settings);
        }
    }

    private void selectSavedSpinner(int id,int position) {
        Spinner spinner=findViewById(id);
        if(spinner!=null&&spinner.getAdapter()!=null&&spinner.getAdapter().getCount()>0)
            spinner.setSelection(Math.max(0,Math.min(position,spinner.getAdapter().getCount()-1)));
    }

    private void saveConnectedDevice() {
        if(headlessMode||TextUtils.isEmpty(serverAdr)||UsbShellCompat.isUsbSelection(serverAdr))return;
        final String id=serverAdr.trim();
        final org.json.JSONObject settings;
        try {
            settings = new org.json.JSONObject(pendingDeviceSettings.toString());
        } catch (org.json.JSONException e) {
            Log.w("KiwaMirror", "Could not copy applied device settings", e);
            return;
        }
        ThreadUtils.workPost(()->{
            String model="",manufacturer="";
            try {
                model=AdbHelper.adbCmd(App.mContext,"-s",id,"shell","getprop","ro.product.model").trim();
                manufacturer=AdbHelper.adbCmd(App.mContext,"-s",id,"shell","getprop","ro.product.manufacturer").trim();
            } catch(Exception e){Log.w("KiwaMirror","Could not read connected device model",e);}
            final String m=model, maker=manufacturer;
            ThreadUtils.post(()->{
                SavedDeviceStore.saveConnected(this,id,m,maker,settings);
                captureDeviceThumbnail(id);
            });
        });
    }

    private void captureDeviceThumbnail(String id) {
        if(Build.VERSION.SDK_INT<Build.VERSION_CODES.N||surfaceView==null||!surfaceView.getHolder().getSurface().isValid())return;
        Bitmap bitmap=Bitmap.createBitmap(320,180,Bitmap.Config.ARGB_8888);
        PixelCopy.request(surfaceView,bitmap,result->{
            if(result!=PixelCopy.SUCCESS){bitmap.recycle();return;}
            File dir=new File(getFilesDir(),"device_thumbnails");
            if(!dir.exists()&&!dir.mkdirs()){bitmap.recycle();return;}
            File target=new File(dir,Integer.toHexString(id.hashCode())+".png");
            try(FileOutputStream out=new FileOutputStream(target)){
                bitmap.compress(Bitmap.CompressFormat.PNG,90,out);
                SavedDeviceStore.updateThumbnail(this,id,target.getAbsolutePath());
            }catch(Exception e){Log.w("KiwaMirror","Could not save thumbnail",e);}
            finally{bitmap.recycle();}
        },new Handler(Looper.getMainLooper()));
    }

    /**
     * 连接成功了，而且成功的显示了画面出来
     */
    protected void connectSuccessExt() {
        Dialog.closeDialogs();
        saveConnectedDevice();
        MirrorSessionNotification.requestOrShow(this, serverAdr);
        if (autoResolutionEnabled && resolutionLimitSource != null) {
            Toast.makeText(context, formatActiveStreamResolutionMessage(), Toast.LENGTH_LONG).show();
        }
    }

    protected void connectExitExt() {
        this.connectExitExt(false);
    }

    /**
     * 连接失败的额外处理
     */
    protected void connectExitExt(boolean userDisconnect) {
        if (!userDisconnect) {  // userDisconnect : 用户主动断开连接
            // 如果自动断开了端口连接，在系统恢复时，重启adb，避免
            // 警告！！！ 重启将会导致 adb 配对过程失效，从而无法连接新设备，需要更智能的重启机制
            // AdbHelper.restartAdb();
        }
        // 移除 adb server 中的端口转发（WiFi 连接创建的 tcp:7008 → tcp:7007），
        // 否则该 forward 会持续占用 7008 端口，之后用 USB 连接会报
        // "bind failed: address already in use"
        final String addressToClean = serverAdr;
        ThreadUtils.workPost(() -> {
            try {
                // ADB forward removal may wait on the ADB transport; keep it off
                // the UI thread and remove only this device's forwarding rule.
                if (!TextUtils.isEmpty(addressToClean)
                        && !UsbShellCompat.isUsbSelection(addressToClean)) {
                    AdbHelper.adbCmd(App.mContext, "-s", addressToClean,
                            "forward", "--remove", "tcp:" + Scrcpy.LOCAL_FORWART_PORT);
                }
            } catch (Exception e) {
                Log.w("Scrcpy", "Could not remove ADB forward during disconnect", e);
            }
        });
        if (headlessMode && !resumeScrcpy && !result_of_Rotation) {
            if (!userDisconnect) {
                Dialog.displayDialog(this, getString(R.string.connect_faild),
                        getString(R.string.connect_faild_ask), () -> {
                            // 重试连接
                            connectScrcpyServer(PreUtils.get(context, Constant.CONTROL_REMOTE_ADDR, ""));
                        }, () -> {
                            // 取消重试
                            finishAndRemoveTask();
                        });
            } else {
                finishAndRemoveTask();
            }
        }
//        Log.i("Scrcpy", "headlessMode： " + headlessMode +
//                " ,resumeScrcpy: " + resumeScrcpy + " ,result_of_Rotation: " + result_of_Rotation);
    }

}
