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
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.ScrollView;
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
                    tvStatus.setText("错误 - " + message);
                    showToast(message);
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
                    } else if (message.contains("已断开")) {
                        updateConnectButton(false);
                        stopTimerSend();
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
        
        settingsView = getLayoutInflater().inflate(R.layout.dialog_settings, null);
        spCharset = (Spinner) settingsView.findViewById(R.id.spCharset);
        prefs = getSharedPreferences("serial_settings", MODE_PRIVATE);

        cbNewLine = (CheckBox) settingsView.findViewById(R.id.cbNewLine);
        cbTimer = (CheckBox) settingsView.findViewById(R.id.cbTimer);
        etTimerGap = (EditText) settingsView.findViewById(R.id.etTimerGap);

        cbAutoScroll = (CheckBox) settingsView.findViewById(R.id.cbAutoScroll);
        cbTimestamp = (CheckBox) settingsView.findViewById(R.id.cbTimestamp);
        etGap = (EditText) settingsView.findViewById(R.id.etGap);
        tvGapLabel = (TextView) settingsView.findViewById(R.id.tvGapLabel);
        tvGapMs = (TextView) settingsView.findViewById(R.id.tvGapMs);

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
        Button btnClear = (Button) settingsView.findViewById(R.id.btnClear);
        Button btnSave = (Button) settingsView.findViewById(R.id.btnSave);
        Button btnMenu = (Button) findViewById(R.id.btnFab);

        btnMenu.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSettingsDialog();
            }
        });

        setupQuickButton(settingsView, R.id.btnCmd1, "AT+RST");
        setupQuickButton(settingsView, R.id.btnCmd2, "AT+GMR");
        setupQuickButton(settingsView, R.id.btnCmd3, "AT+CWLAP");
        setupQuickButton(settingsView, R.id.btnCmd4, "GET_DATA");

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

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            registerReceiver(usbReceiver, new IntentFilter(ACTION_USB_PERMISSION), Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(usbReceiver, new IntentFilter(ACTION_USB_PERMISSION));
        }

        bluetoothAdapter = BluetoothAdapter.getDefaultAdapter();

        btnConnect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (transport != null && transport.isConnected()) {
                    disconnectTransport();
                } else {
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
            }
        });

        btnSave.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { saveReceiveLog(); }
        });
    }

    private void setupQuickButton(View root, int btnId, final String cmdText) {
        Button btn = (Button) root.findViewById(btnId);
        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendData(cmdText, false);
            }
        });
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
        if (transport != null) {
            transport.disconnect();
            transport = null;
        }
        pendingBytes = new byte[0];
        tvStatus.setText("已断开");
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
        final int keepY = svReceive.getScrollY();
        if (cbTimestamp.isChecked()) {
            long now = System.currentTimeMillis();
            if (now - lastChunkTimestamp > getPacketGapMs()) {
                CharSequence cur = tvReceive.getText();
                if (cur.length() > 0 && !cur.toString().endsWith("\n")) {
                    tvReceive.append("\n");
                }
                tvReceive.append(buildTimestampSpan(now));
                // 时间戳另起一行后，丢掉紧跟的空行
                int start = 0;
                while (start < text.length() && (text.charAt(start) == '\n' || text.charAt(start) == '\r')) {
                    start++;
                }
                if (start > 0) {
                    text = text.substring(start);
                }
                lastChunkTimestamp = now;
            }
        }
        tvReceive.append(text);
        applyWrapIndent();
        if (cbAutoScroll.isChecked()) {
            svReceive.post(new Runnable() {
                @Override
                public void run() {
                    svReceive.fullScroll(ScrollView.FOCUS_DOWN);
                }
            });
        } else {
            // 关闭自动滚动：新报文追加后把视图拉回原位置，不被顶动
            svReceive.post(new Runnable() {
                @Override
                public void run() {
                    svReceive.scrollTo(0, keepY);
                }
            });
        }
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

    /** 自动折行、以及报文自带换行后的续行，都缩进到正文列，不跑到时间戳左边 */
    private void applyWrapIndent() {
        CharSequence cs = tvReceive.getText();
        if (!(cs instanceof Spannable)) return;
        Spannable sp = (Spannable) cs;
        // 清掉旧缩进
        LeadingMarginSpan[] old = sp.getSpans(0, sp.length(), LeadingMarginSpan.class);
        for (LeadingMarginSpan s : old) sp.removeSpan(s);
        if (sp.length() == 0 || !cbTimestamp.isChecked()) return;
        int indent = (int) Math.ceil(tvReceive.getPaint().measureText("[59:59.9] "));
        String text = sp.toString();
        int start = 0;
        boolean firstPara = true;
        while (start < text.length()) {
            int nl = text.indexOf('\n', start);
            int cr = text.indexOf('\r', start);
            int br = -1;
            if (nl >= 0 && cr >= 0) br = Math.min(nl, cr);
            else if (nl >= 0) br = nl;
            else br = cr;
            int end = (br == -1) ? text.length() : br;
            if (end > start) {
                // 首段首行顶格（时间戳在最左），其余段首行也缩进一个时间戳宽度
                LeadingMarginSpan span = firstPara
                        ? new LeadingMarginSpan.Standard(0, indent)
                        : new LeadingMarginSpan.Standard(indent, indent);
                sp.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (br == -1) break;
            start = br + 1;
            firstPara = false;
        }
    }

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
                    .apply();
        }
        disconnectTransport();
        try {
            unregisterReceiver(usbReceiver);
        } catch (Exception ignored) {}
        super.onDestroy();
    }
}