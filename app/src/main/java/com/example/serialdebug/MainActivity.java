package com.example.serialdebug;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.ContentValues;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.LeadingMarginSpan;
import android.text.style.RelativeSizeSpan;
import android.util.TypedValue;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.hoho.android.usbserial.driver.UsbSerialPort;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public class MainActivity extends Activity {

    private static final String ACTION_USB_PERMISSION = "com.example.serialdebug.USB_PERMISSION";
    private static final int REQ_BT_PERMISSIONS = 100;
    private static final int REQ_STORAGE_PERMISSION = 101;

    private RadioGroup rgMode;
    private Spinner spBaud, spDataBits, spParity, spStopBits;
    private Spinner spCharset;
    /** 参数对话框视图（四个参数下拉挂在它上面，主界面只显示摘要条） */
    private View paramDialogView;
    private TextView tvParamSummary;
    
    private EditText etSend;
    private TextView tvStatus;
    private TextView tvReceive;
    private ScrollView svReceive;
    
    private CheckBox cbNewLine, cbAutoScroll, cbTimestamp, cbTimer;
    /** 时间戳分包间隔输入框（勾选时间戳后才显示） */
    private EditText etGap;
    private TextView tvGapLabel;
    private TextView tvGapMs;
    /** 定时发送间隔输入框 */
    private EditText etTimerGap;

    /** 日志区字号（设置页一条 SeekBar，拖动即时生效） */
    private SeekBar sbLogSize;
    private TextView tvLogSize;
    private TextView tvLogPreview;
    private static final int LOG_TEXT_MIN = 10;
    private static final int LOG_TEXT_MAX = 20;
    private static final int LOG_TEXT_DEF = 12;

    /** 接收/发送共用的编码下拉，含 HEX（十六进制）方式 */
    private static final String[] CHARSET_NAMES = {
            "UTF-8", "GBK", "GB2312", "GB18030", "BIG5",
            "UTF-16", "UTF-16LE", "UTF-16BE", "ISO-8859-1", "US-ASCII", "HEX"
    };

    /** 时间戳显示用的蓝色 */
    private static final int TIMESTAMP_COLOR = 0xFF1976D2;

    /** 定时发送 */
    private final Handler timerHandler = new Handler(Looper.getMainLooper());
    private final Runnable timerRunnable = new Runnable() {
        @Override
        public void run() {
            if (!cbTimer.isChecked()) {
                return;
            }
            if (transport != null && transport.isConnected()) {
                sendData(etSend.getText().toString(), false);
            }
            timerHandler.postDelayed(this, getTimerIntervalMs());
        }
    };

    /** 待拼接的不完整多字节尾字节（避免中文被拆成两批后乱码） */
    private byte[] pendingBytes = new byte[0];
    /** 上一批数据的时间，用于判断是否另起一行 */
    private long lastChunkTimestamp = 0L;
    /** 报文末尾是否已经处在行首（空文本按已在行首处理，避免第一行前多一个空行） */
    private boolean logAtLineStart = true;
    /** 待写入接收区的日志段（同一帧内多次收到数据会合并成一次写入） */
    private final java.util.ArrayList<CharSequence> pendingLogSegments = new java.util.ArrayList<>();
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    /** 用户手指是否正按在报文区（拖动/选中），此时不去动滚动位置 */
    private boolean logTouching = false;
    /** 日志最长字符数，超出后从头裁掉，避免日志越长越卡、滑不动 */
    private static final int MAX_LOG_CHARS = 120000;
    /** 把队列里的日志一次性写入：既合并了高频刷新，也在选中文本时自动等待 */
    private final Runnable flushPendingLog = new Runnable() {
        @Override
        public void run() {
            if (pendingLogSegments.isEmpty()) return;
            if (tvReceive == null) return;
            if (tvReceive.hasSelection()) {
                uiHandler.postDelayed(this, 200);
                return;
            }
            final int keepY = svReceive.getScrollY();
            SpannableStringBuilder all = new SpannableStringBuilder();
            for (CharSequence seg : pendingLogSegments) all.append(seg);
            pendingLogSegments.clear();
            tvReceive.append(all);
            boolean trimmed = trimLog();
            if (cbAutoScroll.isChecked()) {
                scrollLogToBottom();
            } else if (!trimmed) {
                // 不自动滚动：内容变长后若视口被系统挪动，拉回原位置
                svReceive.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!logTouching && !tvReceive.hasSelection()
                                && svReceive.getScrollY() != keepY) {
                            svReceive.scrollTo(0, keepY);
                        }
                    }
                });
            }
        }
    };
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("mm:ss.S", Locale.US);
    /** 保存失败后等待存储权限的场景标记 */
    private boolean pendingSaveAfterPermission = false;
    
    /** 合并设置页视图（发送设置 + 报文设置） */
    private View settingsView;
    /** 设置项持久化 */
    private android.content.SharedPreferences prefs;

    private SerialTransport transport;

    private UsbManager usbManager;
    private PendingIntent usbPermissionIntent;
    private BroadcastReceiver usbReceiver;

    private BluetoothAdapter bluetoothAdapter;

    private final SerialTransport.Listener dataListener = new SerialTransport.Listener() {
        @Override
        public void onData(final byte[] data) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (isHexMode()) {
                        pendingBytes = new byte[0];
                        emitReceive(bytesToHexString(data) + " ");
                    } else {
                        String text = decodeIncoming(data);
                        if (!TextUtils.isEmpty(text)) {
                            emitReceive(text);
                        }
                    }
                }
            });
        }

        @Override
        public void onError(final String message) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    // USB 线被拔掉或端口失效：直接回到未连接，不用强制退出再重进
                    if (message != null && message.contains("USB")) {
                        handleUsbLost("设备已断开");
                    } else {
                        tvStatus.setText("错误 - " + message);
                        showToast(message);
                    }
                }
            });
        }

        @Override
        public void onStatus(final String message) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    tvStatus.setText(message);
                    if (message.contains("已连接") && !message.contains("断开")) {
                        updateConnectButton(true);
                        startKeepAlive(message);
                    } else if (message.contains("已断开")) {
                        updateConnectButton(false);
                        stopTimerSend();
                        stopKeepAlive();
                    }
                }
            });
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.main);

        // =========================================================
        // 适配状态栏：背景色与界面一致 (#F5F5F5)，并强制使用深色图标，
        // 避免浅色状态栏上看不清时间/电量；布局侧由 fitsSystemWindows 留出空间。
        // =========================================================
        getWindow().setStatusBarColor(android.graphics.Color.parseColor("#F4F5F7"));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            View decor = getWindow().getDecorView();
            int flags = decor.getSystemUiVisibility();
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            decor.setSystemUiVisibility(flags);
        }

        rgMode = (RadioGroup) findViewById(R.id.rgMode);
        paramDialogView = getLayoutInflater().inflate(R.layout.dialog_params, null);
        spBaud = (Spinner) paramDialogView.findViewById(R.id.spBaud);
        spDataBits = (Spinner) paramDialogView.findViewById(R.id.spDataBits);
        spParity = (Spinner) paramDialogView.findViewById(R.id.spParity);
        spStopBits = (Spinner) paramDialogView.findViewById(R.id.spStopBits);
        tvParamSummary = (TextView) findViewById(R.id.tvParamSummary);

        etSend = (EditText) findViewById(R.id.etSend);
        tvStatus = (TextView) findViewById(R.id.tvStatus);
        tvReceive = (TextView) findViewById(R.id.tvReceive);
        svReceive = (ScrollView) findViewById(R.id.svReceive);
        // 手指在报文区上拖动/选中时，不去纠正滚动位置，避免和用户抢
        svReceive.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, android.view.MotionEvent event) {
                int action = event.getActionMasked();
                if (action == android.view.MotionEvent.ACTION_DOWN) {
                    logTouching = true;
                } else if (action == android.view.MotionEvent.ACTION_UP
                        || action == android.view.MotionEvent.ACTION_CANCEL) {
                    logTouching = false;
                }
                return false;
            }
        });
        
        settingsView = getLayoutInflater().inflate(R.layout.dialog_settings, null);
        spCharset = (Spinner) settingsView.findViewById(R.id.spCharset);
        prefs = getSharedPreferences("serial_settings", MODE_PRIVATE);

        cbNewLine = (CheckBox) settingsView.findViewById(R.id.cbNewLine);
        cbTimer = (CheckBox) settingsView.findViewById(R.id.cbTimer);
        etTimerGap = (EditText) settingsView.findViewById(R.id.etTimerGap);

        cbAutoScroll = (CheckBox) findViewById(R.id.cbAutoScroll);
        // 点「自动滚动」整块（勾选框和文字）都能切换
        View autoScrollWrap = findViewById(R.id.llAutoScroll);
        if (autoScrollWrap != null && cbAutoScroll != null) {
            autoScrollWrap.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    cbAutoScroll.setChecked(!cbAutoScroll.isChecked());
                }
            });
        }
        cbTimestamp = (CheckBox) settingsView.findViewById(R.id.cbTimestamp);
        etGap = (EditText) settingsView.findViewById(R.id.etGap);
        tvGapLabel = (TextView) settingsView.findViewById(R.id.tvGapLabel);
        tvGapMs = (TextView) settingsView.findViewById(R.id.tvGapMs);
        sbLogSize = (SeekBar) settingsView.findViewById(R.id.sbLogSize);
        tvLogSize = (TextView) settingsView.findViewById(R.id.tvLogSize);
        tvLogPreview = (TextView) settingsView.findViewById(R.id.tvLogPreview);

        cbTimestamp.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                int visibility = isChecked ? View.VISIBLE : View.GONE;
                tvGapLabel.setVisibility(visibility);
                etGap.setVisibility(visibility);
                tvGapMs.setVisibility(visibility);
            }
        });

        cbTimer.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                timerHandler.removeCallbacks(timerRunnable);
                if (isChecked) {
                    if (transport == null || !transport.isConnected()) {
                        showToast("请先连接");
                        buttonView.setChecked(false);
                        return;
                    }
                    timerHandler.postDelayed(timerRunnable, getTimerIntervalMs());
                }
            }
        });

        Button btnConnect = (Button) findViewById(R.id.btnConnect);
        Button btnSend = (Button) findViewById(R.id.btnSend);
        View btnClear = findViewById(R.id.btnClear);
        Button btnSave = (Button) settingsView.findViewById(R.id.btnSave);
        View btnMenu = findViewById(R.id.btnFab);

        // 齿轮常态缓慢旋转；点击时加速转一圈再打开设置
        final android.animation.ObjectAnimator idleSpin =
                android.animation.ObjectAnimator.ofFloat(btnMenu, "rotation", 0f, 360f);
        idleSpin.setDuration(6000);
        idleSpin.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        idleSpin.setInterpolator(new android.view.animation.LinearInterpolator());
        idleSpin.start();

        btnMenu.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                idleSpin.cancel();
                v.setRotation(0f);
                android.animation.ObjectAnimator anim =
                        android.animation.ObjectAnimator.ofFloat(v, "rotation", 0f, 360f);
                anim.setDuration(420);
                anim.setInterpolator(new android.view.animation.DecelerateInterpolator());
                anim.addListener(new android.animation.AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(android.animation.Animator animation) {
                        idleSpin.start();
                    }
                });
                anim.start();
                v.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        showSettingsDialog();
                    }
                }, 300);
            }
        });

        buildQuickCommands();

        initSpinners();

        AdapterView.OnItemSelectedListener paramListener = new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                refreshParamSummary();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) { }
        };
        spBaud.setOnItemSelectedListener(paramListener);
        spDataBits.setOnItemSelectedListener(paramListener);
        spParity.setOnItemSelectedListener(paramListener);
        spStopBits.setOnItemSelectedListener(paramListener);
        refreshParamSummary();

        // 恢复上次保存的设置项
        spCharset.setSelection(prefs.getInt("charset", 0));
        cbNewLine.setChecked(prefs.getBoolean("newline", false));
        cbTimestamp.setChecked(prefs.getBoolean("timestamp", true));
        cbAutoScroll.setChecked(prefs.getBoolean("autoscroll", true));
        etTimerGap.setText(prefs.getString("timerGap", "100"));
        etGap.setText(prefs.getString("packetGap", "100"));
        // 首次打开时间戳已勾选时，setChecked 不触发监听，需同步一次分包间隔显隐
        int gapVis = cbTimestamp.isChecked() ? View.VISIBLE : View.GONE;
        tvGapLabel.setVisibility(gapVis);
        etGap.setVisibility(gapVis);
        tvGapMs.setVisibility(gapVis);

        // 日志字号：拖动即时改字号并同步预览，松手写入设置
        sbLogSize.setMax(LOG_TEXT_MAX - LOG_TEXT_MIN);
        sbLogSize.setProgress(prefs.getInt("logSize", LOG_TEXT_DEF) - LOG_TEXT_MIN);
        sbLogSize.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                applyLogTextSize(LOG_TEXT_MIN + progress);
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) { }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                prefs.edit().putInt("logSize", LOG_TEXT_MIN + bar.getProgress()).apply();
            }
        });
        applyLogTextSize(prefs.getInt("logSize", LOG_TEXT_DEF));

        findViewById(R.id.tvParamBar).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { showParamDialog(); }
        });

        usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        
        int intentFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            intentFlags |= PendingIntent.FLAG_MUTABLE; 
        }
        
        usbPermissionIntent = PendingIntent.getBroadcast(this, 0,
                new Intent(ACTION_USB_PERMISSION).setPackage(getPackageName()), intentFlags);

        usbReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(intent.getAction())) {
                    // 输入设备被拔掉：立刻收尾成未连接，便于重新点连接
                    handleUsbLost("设备已拔出");
                    return;
                }
                if (ACTION_USB_PERMISSION.equals(intent.getAction())) {
                    synchronized (this) {
                        UsbDevice device;
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice.class);
                        } else {
                            device = (UsbDevice) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                        }
                        
                        boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                        if (granted && device != null) {
                            openUsb(device);
                        } else {
                            showToast("USB被拒! 授权=" + granted + ", 设备=" + (device != null ? "有" : "无"));
                        }
                    }
                }
            }
        };

        IntentFilter usbFilter = new IntentFilter(ACTION_USB_PERMISSION);
        usbFilter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        usbFilter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            registerReceiver(usbReceiver, usbFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(usbReceiver, usbFilter);
        }

        bluetoothAdapter = BluetoothAdapter.getDefaultAdapter();

        btnConnect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (transport != null && transport.isConnected()) {
                    disconnectTransport();
                } else {
                    // 残留的半死连接先清掉，否则会挡住重新连接
                    if (transport != null) {
                        final SerialTransport old = transport;
                        transport = null;
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    old.disconnect();
                                } catch (Exception ignored) { }
                            }
                        }).start();
                        updateConnectButton(false);
                    }
                    connectSelected();
                }
            }
        });

        btnSend.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { sendData(etSend.getText().toString(), false); }
        });

        btnClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                tvReceive.setText("");
                pendingBytes = new byte[0];
                uiHandler.removeCallbacks(flushPendingLog);
                pendingLogSegments.clear();
                logAtLineStart = true;
                lastChunkTimestamp = 0L;
            }
        });

        btnSave.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { saveReceiveLog(); }
        });
    }

    /** 快捷指令：横向标签切换模块，点哪个标签就只显示那一组指令 */
    private void buildQuickCommands() {
        String[] tabNames = new String[]{"基础", "4G 网络", "2G 短信", "WiFi", "蓝牙", "定位", "串口"};
        String[][] groups = new String[][]{
                {"基础指令",
                        "AT|测试连通", "ATE0|关回显", "ATE1|开回显", "AT+GMR|查固件版本",
                        "ATI|查模块信息", "AT+RST|重启模块", "AT&F|恢复出厂设置",
                        "AT+CMEE=1|开详细错误码"},
                {"EC20 / 4G 移动网络",
                        "AT+CPIN?|查SIM卡", "AT+CSQ|查信号质量", "AT+CREG?|查网络注册",
                        "AT+CEREG?|查LTE注册", "AT+COPS?|查运营商", "AT+QNWINFO|查网络信息",
                        "AT+CGDCONT?|查APN", "AT+CGATT?|查附着状态", "AT+CGPADDR|查本机IP",
                        "AT+CGSN|查IMEI", "AT+QCCID|查ICCID", "AT+QENG=\"servingcell\"|查服务小区",
                        "AT+CFUN=1|开射频", "AT+QPOWD|关机"},
                {"SIM800 / 2G 短信",
                        "AT+CSQ|查信号质量", "AT+CREG?|查网络注册", "AT+COPS?|查运营商",
                        "AT+CMGF=1|短信文本模式", "AT+CMGS=\"10086\"|发短信", "AT+CMGR=1|读第1条短信",
                        "AT+CMGD=1|删第1条短信", "AT+CSCS=\"GSM\"|设字符集", "AT+CSTT|设APN",
                        "AT+CIICR|激活GPRS", "AT+CIFSR|查本机IP", "AT+CIPSHUT|关GPRS"},
                {"WiFi 模块 ESP",
                        "AT+CWMODE?|查WiFi模式", "AT+CWLAP|扫描附近WiFi", "AT+CWJAP|连接WiFi",
                        "AT+CWAUTOCONN=1|开机自动连", "AT+CIFSR|查本机IP", "AT+CIPSTATUS|查连接状态",
                        "AT+CIPSTART|建TCP连接", "AT+CIPSEND|发数据", "AT+CIPMUX=1|多连接模式",
                        "AT+CIPMODE=1|透传模式", "AT+RST|重启模块"},
                {"蓝牙模块 HC-05",
                        "AT|测试连通", "AT+NAME?|查模块名", "AT+NAME=HC05|改模块名",
                        "AT+ADDR?|查MAC地址", "AT+PSWD?|查配对码", "AT+PSWD=1234|改配对码",
                        "AT+UART?|查串口参数", "AT+ROLE=0|设从机", "AT+ROLE=1|设主机",
                        "AT+RESET|重启模块"},
                {"GNSS / 定位",
                        "AT+CGNSPWR=1|开GPS电源", "AT+CGNSINF|读定位信息", "AT+CGPS=1|开GPS",
                        "AT+CGPSINFO|读GPS信息", "AT+CGPSSTATUS?|查定位状态",
                        "AT+QGPS=1|开GNSS(移远)", "AT+QGPSLOC?|读位置(移远)", "AT+QGPSEND|关GNSS(移远)"},
                {"串口 / 本地",
                        "AT+UART?|查串口参数", "AT+IPR?|查波特率", "AT+IPR=115200|设波特率115200",
                        "AT+UART=115200,8,1,0,0|设串口参数", "GET_DATA|请求数据"}
        };
        LinearLayout tabBar =
                (LinearLayout) settingsView.findViewById(R.id.llCmdTabs);
        LinearLayout container =
                (LinearLayout) settingsView.findViewById(R.id.llQuickCmds);
        if (tabBar == null || container == null) return;
        tabBar.removeAllViews();
        container.removeAllViews();
        // 指令区固定高度，区内自己滚动：不让设置页外层 ScrollView 抢走滑动
        final ScrollView svQuickCmds = (ScrollView) settingsView.findViewById(R.id.svQuickCmds);
        if (svQuickCmds != null) {
            svQuickCmds.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View v, android.view.MotionEvent event) {
                    if (v.getParent() != null) {
                        v.getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    return false;
                }
            });
        }
        final java.util.ArrayList<TextView> tabs = new java.util.ArrayList<>();
        final java.util.ArrayList<LinearLayout> panels = new java.util.ArrayList<>();

        int seq = 0;
        for (int g = 0; g < groups.length; g++) {
            // 标签
            TextView tab = new TextView(this);
            String name = g < tabNames.length ? tabNames[g] : groups[g][0];
            tab.setText(name);
            tab.setTextSize(12);
            tab.setGravity(android.view.Gravity.CENTER);
            tab.setPadding(dp(12), dp(5), dp(12), dp(5));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            if (g > 0) tlp.leftMargin = dp(8);
            tab.setLayoutParams(tlp);
            tabs.add(tab);

            // 该组的指令面板
            LinearLayout panel = new LinearLayout(this);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
            String[] group = groups[g];
            LinearLayout row = null;
            int col = 0;
            for (int i = 1; i < group.length; i++) {
                if (col == 0) {
                    row = new LinearLayout(this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT);
                    if (panel.getChildCount() > 0) rp.topMargin = dp(5);
                    row.setLayoutParams(rp);
                    panel.addView(row);
                }
                String[] parts = group[i].split("\\|");
                seq++;
                // key 按「组序号 + 组内序号」命名，以后组顺序调整时自定义内容不错位
                View btn = createQuickButton(row, "c" + g + "_" + i, parts[0], parts.length > 1 ? parts[1] : "");
                if (col == 0) {
                    android.widget.LinearLayout.LayoutParams bp =
                            (android.widget.LinearLayout.LayoutParams) btn.getLayoutParams();
                    bp.leftMargin = 0;
                    bp.rightMargin = dp(5);
                    btn.setLayoutParams(bp);
                }
                row.addView(btn);
                col++;
                if (col == 3) col = 0;
            }
            // 不足一行时补空位，保证每列等宽
            while (col != 0 && col < 3) {
                View placeholder = new View(this);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1f);
                lp.rightMargin = dp(5);
                placeholder.setLayoutParams(lp);
                row.addView(placeholder);
                col++;
            }
            container.addView(panel);
            panels.add(panel);

            final int index = g;
            tab.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    selectCmdTab(tabs, panels, index);
                }
            });
            tabBar.addView(tab);
        }
        selectCmdTab(tabs, panels, 0);
    }

    /** 选中某个模块标签：只显示该组指令 */
    private void selectCmdTab(java.util.List<TextView> tabs, java.util.List<LinearLayout> panels, int index) {
        for (int i = 0; i < tabs.size(); i++) {
            boolean on = i == index;
            TextView tab = tabs.get(i);
            tab.setTextColor(on ? 0xFFFFFFFF : 0xFF5A6673);
            tab.setBackgroundResource(on ? R.drawable.tab_on : R.drawable.tab_off);
            tab.setTypeface(null, on ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            if (i < panels.size()) {
                panels.get(i).setVisibility(on ? View.VISIBLE : View.GONE);
            }
        }
        // 换组后指令区回到顶部
        ScrollView sv = (ScrollView) settingsView.findViewById(R.id.svQuickCmds);
        if (sv != null) sv.scrollTo(0, 0);
    }

    /** 一条快捷指令按钮：点击发送，长按可改名称和指令内容（存 prefs） */
    private View createQuickButton(android.widget.LinearLayout parent, final String key,
                                   final String defaultCmd, final String defaultLabel) {
        View btn = getLayoutInflater().inflate(R.layout.item_quick_cmd, parent, false);
        final String keyCmd = "cmd_" + key + "_text";
        final String keyLabel = "cmd_" + key + "_label";
        applyQuickButton(btn, prefs.getString(keyCmd, defaultCmd), prefs.getString(keyLabel, defaultLabel));
        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendData(prefs.getString(keyCmd, defaultCmd), false);
            }
        });
        btn.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                showEditCmdDialog(v, keyCmd, keyLabel, defaultCmd, defaultLabel);
                return true;
            }
        });
        return btn;
    }

    /** 把指令和中文说明写进按钮的两行文字里，指令太长时自动缩小字号 */
    private void applyQuickButton(View btn, String cmd, String label) {
        TextView tvCmd = (TextView) btn.findViewById(R.id.tvCmdText);
        TextView tvLabel = (TextView) btn.findViewById(R.id.tvCmdLabel);
        if (tvCmd == null || tvLabel == null) return;
        tvCmd.setText(cmd);
        tvLabel.setText(label == null ? "" : label);
        int size = cmd.length() > 11 ? 9 : (cmd.length() > 8 ? 10 : 11);
        tvCmd.setTextSize(size);
    }

    /** dp 转像素 */
    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 应用日志字号：正文与行距一起缩放，设置页预览同步跟着变 */
    private void applyLogTextSize(int sp) {
        if (sp < LOG_TEXT_MIN) sp = LOG_TEXT_MIN;
        if (sp > LOG_TEXT_MAX) sp = LOG_TEXT_MAX;
        if (tvReceive != null) {
            tvReceive.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            tvReceive.setLineSpacing(dp(sp / 4), 1f);
        }
        if (tvLogPreview != null) {
            tvLogPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
            tvLogPreview.setLineSpacing(dp(sp / 4), 1f);
            tvLogPreview.setText(buildLogPreview());
        }
        if (tvLogSize != null) {
            tvLogSize.setText(String.valueOf(sp));
        }
    }

    /** 设置页里的日志预览：与日志区同一套渲染（蓝色小号时间戳 + 顶格报文） */
    private CharSequence buildLogPreview() {
        String stamp = "[14:32:05] ";
        SpannableStringBuilder sb = new SpannableStringBuilder();
        sb.append(stamp);
        sb.setSpan(new RelativeSizeSpan(0.85f), 0, stamp.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new ForegroundColorSpan(TIMESTAMP_COLOR), 0, stamp.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.append("AT+CSQ\n+CSQ: 20,99");
        return sb;
    }

    /** 编辑某个快捷指令：改中文说明和实际发送的指令 */
    private void showEditCmdDialog(final View btn, final String keyCmd, final String keyLabel,
                                   final String defaultCmd, final String defaultLabel) {
        View view = getLayoutInflater().inflate(R.layout.dialog_cmd, null);
        final EditText etLabel = (EditText) view.findViewById(R.id.etCmdLabel);
        final EditText etCmd = (EditText) view.findViewById(R.id.etCmdText);
        etLabel.setText(prefs.getString(keyLabel, defaultLabel));
        etCmd.setText(prefs.getString(keyCmd, defaultCmd));
        etCmd.setSelection(etCmd.getText().length());
        new AlertDialog.Builder(this)
                .setTitle("编辑快捷指令")
                .setView(view)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String cmd = etCmd.getText().toString().trim();
                        String label = etLabel.getText().toString().trim();
                        if (cmd.length() == 0) {
                            showToast("指令不能为空");
                            return;
                        }
                        prefs.edit().putString(keyCmd, cmd).putString(keyLabel, label).apply();
                        applyQuickButton(btn, cmd, label);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 复用对话框视图前先从旧 parent 摘除，避免二次 setView 崩溃 */
    private void detachFromParent(View v) {
        if (v.getParent() instanceof android.view.ViewGroup) {
            ((android.view.ViewGroup) v.getParent()).removeView(v);
        }
    }

    /** 弹出合并设置页（发送设置 + 报文设置） */
    private void showSettingsDialog() {
        detachFromParent(settingsView);
        new AlertDialog.Builder(this)
                .setTitle("设置")
                .setView(settingsView)
                .setNegativeButton("关闭", null)
                .show();
    }

    private void initSpinners() {
        ArrayAdapter<Integer> baudAdapter = new ArrayAdapter<>(this, R.layout.spinner_item, new Integer[]{1200, 2400, 4800, 9600, 19200, 38400, 57600, 115200, 230400, 460800, 921600});
        baudAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spBaud.setAdapter(baudAdapter);
        spBaud.setSelection(7); 

        ArrayAdapter<Integer> dataAdapter = new ArrayAdapter<>(this, R.layout.spinner_item, new Integer[]{5, 6, 7, 8});
        dataAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spDataBits.setAdapter(dataAdapter);
        spDataBits.setSelection(3); 

        String[] parityArray = {"无", "偶", "奇", "Mark", "Space"};
        ArrayAdapter<String> parityAdapter = new ArrayAdapter<>(this, R.layout.spinner_item, parityArray);
        parityAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spParity.setAdapter(parityAdapter);
        spParity.setSelection(0); 

        String[] stopArray = {"1", "1.5", "2"};
        ArrayAdapter<String> stopAdapter = new ArrayAdapter<>(this, R.layout.spinner_item, stopArray);
        stopAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spStopBits.setAdapter(stopAdapter);
        spStopBits.setSelection(0); 

        ArrayAdapter<String> charsetAdapter = new ArrayAdapter<>(this, R.layout.spinner_item, CHARSET_NAMES);
        charsetAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item);
        spCharset.setAdapter(charsetAdapter);
        spCharset.setSelection(0);
        spCharset.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                // 切换编码后丢弃旧的残留字节，避免用新编码解旧数据
                pendingBytes = new byte[0];
                if (prefs != null) prefs.edit().putInt("charset", position).apply();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) { }
        });
    }

    /** 刷新顶栏参数摘要：115200 · 8N1 */
    private void refreshParamSummary() {
        if (tvParamSummary == null || spBaud == null) return;
        String[] parityChar = {"N", "E", "O", "M", "S"};
        String text = spBaud.getSelectedItem() + " · "
                + spDataBits.getSelectedItem()
                + parityChar[spParity.getSelectedItemPosition()]
                + spStopBits.getSelectedItem();
        tvParamSummary.setText(text);
    }

    /** 弹出串口参数设置对话框 */
    private void showParamDialog() {
        detachFromParent(paramDialogView);
        new AlertDialog.Builder(this)
                .setTitle("串口参数")
                .setView(paramDialogView)
                .setPositiveButton("确定", null)
                .setNegativeButton("取消", null)
                .show();
    }

    private int getBaudRate() { return Integer.parseInt(spBaud.getSelectedItem().toString()); }
    private int getDataBits() { return Integer.parseInt(spDataBits.getSelectedItem().toString()); }
    
    private int getParity() {
        int pos = spParity.getSelectedItemPosition();
        switch (pos) {
            case 1: return UsbSerialPort.PARITY_EVEN;
            case 2: return UsbSerialPort.PARITY_ODD;
            case 3: return UsbSerialPort.PARITY_MARK;
            case 4: return UsbSerialPort.PARITY_SPACE;
            default: return UsbSerialPort.PARITY_NONE;
        }
    }

    private int getStopBits() {
        int pos = spStopBits.getSelectedItemPosition();
        switch (pos) {
            case 1: return UsbSerialPort.STOPBITS_1_5;
            case 2: return UsbSerialPort.STOPBITS_2;
            default: return UsbSerialPort.STOPBITS_1;
        }
    }

    private String getCharsetName() {
        if (spCharset != null && spCharset.getSelectedItem() != null) {
            return spCharset.getSelectedItem().toString();
        }
        return "UTF-8";
    }

    private Charset getCharset() {
        String name = "UTF-8";
        if (spCharset != null && spCharset.getSelectedItem() != null) {
            name = spCharset.getSelectedItem().toString();
        }
        // Android 没有内置 GB2312 字符集，GBK 是其超集，直接用 GBK 编解码
        if ("GB2312".equalsIgnoreCase(name)) {
            name = "GBK";
        }
        try {
            return Charset.forName(name);
        } catch (Exception e) {
            return Charset.forName("UTF-8");
        }
    }

    /** 把收到的字节按所选编码解码；不完整的尾部字节留到下一批拼接 */
    private String decodeIncoming(byte[] data) {
        byte[] all;
        if (pendingBytes.length > 0) {
            all = new byte[pendingBytes.length + data.length];
            System.arraycopy(pendingBytes, 0, all, 0, pendingBytes.length);
            System.arraycopy(data, 0, all, pendingBytes.length, data.length);
        } else {
            all = data;
        }

        ByteBuffer in = ByteBuffer.wrap(all);
        CharBuffer out = CharBuffer.allocate(all.length * 2 + 64);
        CharsetDecoder decoder = getCharset().newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        try {
            decoder.decode(in, out, false);
            pendingBytes = new byte[in.remaining()];
            in.get(pendingBytes);
        } catch (Exception e) {
            pendingBytes = new byte[0];
            return new String(all, getCharset());
        }
        out.flip();
        String text = out.toString();

        // 残尾超过 8 字节说明不是正常的多字节截断，强解掉避免一直卡着
        if (pendingBytes.length > 8) {
            byte[] extra = pendingBytes;
            pendingBytes = new byte[0];
            ByteBuffer pin = ByteBuffer.wrap(extra);
            CharBuffer pout = CharBuffer.allocate(extra.length * 2 + 8);
            try {
                CharsetDecoder d2 = getCharset().newDecoder()
                        .onMalformedInput(CodingErrorAction.REPLACE)
                        .onUnmappableCharacter(CodingErrorAction.REPLACE);
                d2.decode(pin, pout, true);
                d2.flush(pout);
            } catch (Exception ignored) { }
            pout.flip();
            text = text + pout.toString();
        }
        return text;
    }

    private void connectSelected() {
        if (rgMode.getCheckedRadioButtonId() == R.id.rbUsb) {
            connectUsb();
        } else {
            connectBluetooth();
        }
    }

    private void connectUsb() {
        if (transport != null && transport.isConnected()) {
            showToast("已经连接");
            return;
        }
        usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        if (usbManager == null) {
            showToast("USB服务不可用");
            return;
        }
        Map<String, UsbDevice> list = usbManager.getDeviceList();
        if (list == null || list.isEmpty()) {
            showToast("未发现USB设备，请用OTG连接");
            return;
        }
        UsbDevice device = list.values().iterator().next();
        if (!usbManager.hasPermission(device)) {
            showToast("请允许USB权限");
            usbManager.requestPermission(device, usbPermissionIntent);
            return;
        }
        openUsb(device);
    }

    private void openUsb(UsbDevice device) {
        disconnectTransport();
        try {
            UsbSerialTransport usb = new UsbSerialTransport(usbManager, device);
            usb.setListener(dataListener);
            transport = usb;
            usb.connect(getBaudRate(), getDataBits(), getStopBits(), getParity());
        } catch (Exception e) {
            transport = null;
            showToast("USB连接失败: " + e.getMessage());
        }
    }

    private void connectBluetooth() {
        if (bluetoothAdapter == null) {
            showToast("本机不支持蓝牙");
            return;
        }

        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission("android.permission.BLUETOOTH_CONNECT") != PackageManager.PERMISSION_GRANTED ||
                checkSelfPermission("android.permission.BLUETOOTH_SCAN") != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{
                        "android.permission.BLUETOOTH_CONNECT",
                        "android.permission.BLUETOOTH_SCAN"
                }, REQ_BT_PERMISSIONS);
                return;
            }
        } else {
            if (checkSelfPermission("android.permission.ACCESS_FINE_LOCATION") != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{"android.permission.ACCESS_FINE_LOCATION"}, REQ_BT_PERMISSIONS);
                return;
            }
        }

        if (!bluetoothAdapter.isEnabled()) {
            showToast("请先打开蓝牙");
            return;
        }

        Set<BluetoothDevice> pairedDevices = bluetoothAdapter.getBondedDevices();
        if (pairedDevices == null || pairedDevices.isEmpty()) {
            showToast("没有已配对设备，请先在系统蓝牙中配对");
            return;
        }

        final BluetoothDevice[] devices = pairedDevices.toArray(new BluetoothDevice[0]);
        String[] items = new String[devices.length];

        for (int i = 0; i < devices.length; i++) {
            String name = "未知设备";
            if (Build.VERSION.SDK_INT < 31 || checkSelfPermission("android.permission.BLUETOOTH_CONNECT") == PackageManager.PERMISSION_GRANTED) {
                name = devices[i].getName();
            }
            items[i] = name + "\n" + devices[i].getAddress();
        }

        new AlertDialog.Builder(this)
                .setTitle("选择蓝牙串口设备")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        openBluetooth(devices[which]);
                    }
                }).show();
    }

    private void openBluetooth(BluetoothDevice device) {
        disconnectTransport();
        final BluetoothSppTransport bt = new BluetoothSppTransport(device);
        bt.setListener(dataListener);
        transport = bt;

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    bt.connect(getBaudRate(), getDataBits(), getStopBits(), getParity());
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            showToast("蓝牙连接失败: " + e.getMessage());
                            tvStatus.setText("连接失败");
                        }
                    });
                }
            }
        }).start();
    }

    private void sendData(String text, boolean silent) {
        if (transport == null || !transport.isConnected()) {
            if (!silent) showToast("请先连接");
            return;
        }

        if (TextUtils.isEmpty(text)) return;

        byte[] data;
        try {
            if (isHexMode()) {
                data = hexStringToBytes(text);
                if (data == null) {
                    if (!silent) showToast("HEX格式错误，请检查输入");
                    return;
                }
            } else {
                data = text.getBytes(getCharset());
            }

            if (cbNewLine.isChecked() && !isHexMode()) {
                byte[] newLineBytes = "\r\n".getBytes(getCharset());
                byte[] merged = new byte[data.length + newLineBytes.length];
                System.arraycopy(data, 0, merged, 0, data.length);
                System.arraycopy(newLineBytes, 0, merged, data.length, newLineBytes.length);
                data = merged;
            }
        } catch (Exception e) {
            if (!silent) showToast("数据解析错误");
            return;
        }

        final byte[] finalData = data;
        final SerialTransport current = transport;

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    current.send(finalData);
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            showToast("发送失败: " + e.getMessage());
                        }
                    });
                }
            }
        }).start();
    }

    private void disconnectTransport() {
        stopTimerSend();
        stopKeepAlive();
        if (transport != null) {
            try {
                transport.disconnect();
            } catch (Exception ignored) { }
            transport = null;
        }
        pendingBytes = new byte[0];
        tvStatus.setText("已断开");
        updateConnectButton(false);
    }

    /** 连接期间起常驻前台服务：App 在后台或熄屏时进程不被冻结，日志继续接收 */
    private void startKeepAlive(String statusText) {
        String mode = (statusText != null && statusText.contains("蓝牙")) ? "蓝牙" : "USB";
        Intent intent = new Intent(this, SerialKeepAliveService.class);
        intent.putExtra(SerialKeepAliveService.EXTRA_MODE, mode);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent);
            } else {
                startService(intent);
            }
        } catch (Exception ignored) { }
    }

    private void stopKeepAlive() {
        try {
            stopService(new Intent(this, SerialKeepAliveService.class));
        } catch (Exception ignored) { }
    }

    /** USB 输入设备拔出/读取失败：清掉连接并恢复成「连接」按钮，不用重启软件 */
    private void handleUsbLost(String statusText) {
        if (!(transport instanceof UsbSerialTransport)) return;
        final SerialTransport old = transport;
        transport = null;
        stopTimerSend();
        stopKeepAlive();
        pendingBytes = new byte[0];
        // 设备已不在，关闭动作放后台，避免主线程卡住
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    old.disconnect();
                } catch (Exception ignored) { }
            }
        }).start();
        tvStatus.setText(statusText);
        updateConnectButton(false);
    }

    /** 连接按钮随状态切换：未连接=绿「连接」，已连接=红「断开」 */
    private void updateConnectButton(boolean connected) {
        Button btn = (Button) findViewById(R.id.btnConnect);
        if (btn == null) return;
        btn.setText(connected ? "断开" : "连接");
        btn.setBackgroundResource(connected ? R.drawable.btn_red : R.drawable.btn_green);
    }

    /** 定时发送间隔，默认 100ms，取值 10~60000 */
    private long getTimerIntervalMs() {
        if (etTimerGap != null) {
            String value = etTimerGap.getText().toString().trim();
            try {
                int gap = Integer.parseInt(value);
                if (gap >= 10 && gap <= 60000) {
                    return gap;
                }
            } catch (Exception ignored) { }
        }
        return 100L;
    }

    private void stopTimerSend() {
        timerHandler.removeCallbacks(timerRunnable);
        if (cbTimer != null && cbTimer.isChecked()) {
            cbTimer.setChecked(false);
        }
    }

    /** 当前是否 HEX 方式（编码下拉选到 HEX） */
    private boolean isHexMode() {
        return "HEX".equals(getCharsetName());
    }

    /** 时间戳分包间隔，默认 100ms，取值 0~5000 */
    private long getPacketGapMs() {
        if (etGap != null) {
            String value = etGap.getText().toString().trim();
            try {
                int gap = Integer.parseInt(value);
                if (gap >= 0 && gap <= 5000) {
                    return gap;
                }
            } catch (Exception ignored) { }
        }
        return 100L;
    }

    /** 把一段数据写入接收区；开启时间戳时按分包间隔断行并打上时间 */
    private void emitReceive(String text) {
        if (text == null) return;
        // 报文已处在行首时，设备自带的开头 \r\n 会被渲染成空行，先丢掉
        if (logAtLineStart) {
            int s = 0;
            while (s < text.length() && (text.charAt(s) == '\n' || text.charAt(s) == '\r')) {
                s++;
            }
            if (s > 0) text = text.substring(s);
        }
        // 纯空行/纯空白的包不写入，避免一上来就凭空换行
        if (text.trim().length() == 0) return;

        SpannableStringBuilder seg = new SpannableStringBuilder();
        if (cbTimestamp.isChecked()) {
            long now = System.currentTimeMillis();
            if (now - lastChunkTimestamp > getPacketGapMs()) {
                // 上一条不是以换行结尾时先补一个换行，报文才从新行首开始
                if (!logAtLineStart) {
                    seg.append('\n');
                }
                seg.append(buildTimestampSpan(now));
                lastChunkTimestamp = now;
            }
        }
        seg.append(text);
        logAtLineStart = text.endsWith("\n") || text.endsWith("\r");

        // 入队后合并写入：高频数据只在同一帧写一次，避免频繁重排导致卡顿和视口乱跳
        if (pendingLogSegments.size() > 4000) {
            pendingLogSegments.clear();
        }
        pendingLogSegments.add(seg);
        uiHandler.removeCallbacks(flushPendingLog);
        uiHandler.post(flushPendingLog);
    }

    /** 日志过长时从头裁掉一段，保证滚动顺滑；返回是否发生过裁剪 */
    private boolean trimLog() {
        CharSequence cs = tvReceive.getText();
        if (!(cs instanceof android.text.Editable)) return false;
        android.text.Editable ed = (android.text.Editable) cs;
        int len = ed.length();
        if (len <= MAX_LOG_CHARS) return false;
        int cutTo = len - MAX_LOG_CHARS + MAX_LOG_CHARS / 5;
        if (cutTo <= 0) return false;
        int nl = ed.toString().indexOf('\n', cutTo);
        if (nl < 0) nl = cutTo - 1;
        int cutEnd = nl + 1;
        int lines = 0;
        for (int i = 0; i < cutEnd; i++) {
            if (ed.charAt(i) == '\n') lines++;
        }
        int shift = lines * Math.max(1, tvReceive.getLineHeight());
        try {
            ed.delete(0, cutEnd);
        } catch (Exception e) {
            return false;
        }
        if (!logTouching) {
            int y = svReceive.getScrollY() - shift;
            if (y < 0) y = 0;
            svReceive.scrollTo(0, y);
        }
        return true;
    }

    /** 报文滚到底部：直接算目标位置后 scrollTo，不请求焦点 */
    private void scrollLogToBottom() {
        svReceive.post(new Runnable() {
            @Override
            public void run() {
                int target = tvReceive.getHeight() - svReceive.getHeight()
                        + svReceive.getPaddingTop() + svReceive.getPaddingBottom();
                if (target < 0) target = 0;
                svReceive.scrollTo(0, target);
            }
        });
    }

    /** 蓝色、短格式、固定长度的时间戳：[mm:ss.S] 后跟一个空格，正文统一从同一列开始 */
    private CharSequence buildTimestampSpan(long now) {
        String ts = "[" + timeFormat.format(new Date(now)) + "] ";
        SpannableStringBuilder ssb = new SpannableStringBuilder(ts);
        ssb.setSpan(new RelativeSizeSpan(0.85f), 0, ssb.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ssb.setSpan(new ForegroundColorSpan(TIMESTAMP_COLOR), 0, ssb.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return ssb;
    }

    /** 报文全部顶格显示（不再做续行缩进对齐） */

    /** 保存接收区内容到 Download/SerialDebug 目录 */
    private void saveReceiveLog() {
        final String content = tvReceive.getText().toString();
        if (TextUtils.isEmpty(content)) {
            showToast("接收区为空，没有可保存的内容");
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
                && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            pendingSaveAfterPermission = true;
            requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE_PERMISSION);
            return;
        }
        writeLogAsync(content);
    }

    private void writeLogAsync(final String content) {
        final String fileName = "串口日志_"
                + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".txt";
        new Thread(new Runnable() {
            @Override
            public void run() {
                String savedPath = null;
                Exception error = null;
                try {
                    byte[] bytes = content.getBytes(Charset.forName("UTF-8"));
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        ContentValues values = new ContentValues();
                        values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                        values.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                        values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                                Environment.DIRECTORY_DOWNLOADS + "/SerialDebug");
                        Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                        if (uri == null) throw new Exception("无法在下载目录创建文件");
                        OutputStream os = getContentResolver().openOutputStream(uri);
                        if (os == null) throw new Exception("无法写入文件");
                        os.write(bytes);
                        os.flush();
                        os.close();
                        savedPath = "Download/SerialDebug/" + fileName;
                    } else {
                        File dir = new File(Environment.getExternalStoragePublicDirectory(
                                Environment.DIRECTORY_DOWNLOADS), "SerialDebug");
                        if (!dir.exists() && !dir.mkdirs()) {
                            throw new Exception("无法创建目录 " + dir.getAbsolutePath());
                        }
                        File file = new File(dir, fileName);
                        FileOutputStream fos = new FileOutputStream(file);
                        fos.write(bytes);
                        fos.flush();
                        fos.close();
                        MediaScannerConnection.scanFile(MainActivity.this,
                                new String[]{file.getAbsolutePath()}, new String[]{"text/plain"}, null);
                        savedPath = file.getAbsolutePath();
                    }
                } catch (Exception e) {
                    error = e;
                }

                final String path = savedPath;
                final Exception err = error;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (path != null) {
                            showToast("日志已保存: " + path);
                        } else {
                            showToast("保存失败: " + (err == null ? "未知错误" : err.getMessage()));
                        }
                    }
                });
            }
        }).start();
    }

    private void showToast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private String bytesToHexString(byte[] bytes) {
        if (bytes == null) return "";
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02X ", b));
        }
        return sb.toString().trim();
    }

    private byte[] hexStringToBytes(String hexString) {
        if (hexString == null || hexString.equals("")) return new byte[0];
        hexString = hexString.replace(" ", "").toUpperCase();
        int length = hexString.length() / 2;
        char[] hexChars = hexString.toCharArray();
        byte[] d = new byte[length];
        for (int i = 0; i < length; i++) {
            int pos = i * 2;
            try {
                d[i] = (byte) (charToByte(hexChars[pos]) << 4 | charToByte(hexChars[pos + 1]));
            } catch (Exception e) {
                return null;
            }
        }
        return d;
    }

    private byte charToByte(char c) {
        return (byte) "0123456789ABCDEF".indexOf(c);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_BT_PERMISSIONS) {
            boolean allGranted = true;
            for (int result : grantResults) {
                if (result != PackageManager.PERMISSION_GRANTED) {
                    allGranted = false;
                    break;
                }
            }
            if (allGranted) {
                connectBluetooth();
            } else {
                showToast("蓝牙权限被拒绝");
            }
        } else if (requestCode == REQ_STORAGE_PERMISSION) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (granted && pendingSaveAfterPermission) {
                pendingSaveAfterPermission = false;
                saveReceiveLog();
            } else {
                pendingSaveAfterPermission = false;
                showToast("未获得存储权限，无法保存日志");
            }
        }
    }

    @Override
    protected void onDestroy() {
        if (prefs != null) {
            prefs.edit()
                    .putBoolean("newline", cbNewLine.isChecked())
                    .putBoolean("timestamp", cbTimestamp.isChecked())
                    .putBoolean("autoscroll", cbAutoScroll.isChecked())
                    .putString("timerGap", etTimerGap.getText().toString())
                    .putString("packetGap", etGap.getText().toString())
                    .putInt("logSize", LOG_TEXT_MIN + sbLogSize.getProgress())
                    .apply();
        }
        disconnectTransport();
        uiHandler.removeCallbacks(flushPendingLog);
        pendingLogSegments.clear();
        try {
            unregisterReceiver(usbReceiver);
        } catch (Exception ignored) {}
        super.onDestroy();
    }
}