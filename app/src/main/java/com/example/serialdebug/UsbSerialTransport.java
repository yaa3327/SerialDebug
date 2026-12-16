package com.example.serialdebug;

import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbManager;

import com.hoho.android.usbserial.driver.UsbSerialDriver;
import com.hoho.android.usbserial.driver.UsbSerialPort;
import com.hoho.android.usbserial.driver.UsbSerialProber;

import java.util.Arrays;
import java.util.List;

public class UsbSerialTransport implements SerialTransport {

    private final UsbManager manager;
    private final UsbDevice device;

    private UsbSerialPort port;
    private UsbDeviceConnection connection;
    private volatile boolean running = false;
    private Thread readThread;
    private Listener listener;

    public UsbSerialTransport(UsbManager manager, UsbDevice device) {
        this.manager = manager;
        this.device = device;
    }

    @Override
    public void setListener(Listener listener) {
        this.listener = listener;
    }

    @Override
    public boolean isConnected() {
        return running && port != null;
    }

    @Override
    public void connect(int baudRate, int dataBits, int stopBits, int parity) throws Exception {
        if (!manager.hasPermission(device)) {
            throw new Exception("没有USB权限");
        }

        UsbSerialDriver driver = UsbSerialProber.getDefaultProber().probeDevice(device);

        if (driver == null) {
            List<UsbSerialDriver> drivers =
                    UsbSerialProber.getDefaultProber().findAllDrivers(manager);
            for (int i = 0; i < drivers.size(); i++) {
                UsbSerialDriver d = drivers.get(i);
                if (d.getDevice().equals(device)) {
                    driver = d;
                    break;
                }
            }
        }

        if (driver == null) {
            throw new Exception("不支持的USB串口芯片");
        }

        port = driver.getPorts().get(0);
        connection = manager.openDevice(device);

        if (connection == null) {
            throw new Exception("打开USB设备失败");
        }

        port.open(connection);
        
        // 动态设置串口参数
        port.setParameters(baudRate, dataBits, stopBits, parity);

        running = true;
        startReadThread();

        if (listener != null) {
            listener.onStatus("USB已连接 (" + baudRate + "," + dataBits + "," + stopBits + "," + parity + ")");
        }
    }

    private void startReadThread() {
        readThread = new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] buffer = new byte[256];
                while (running) {
                    try {
                        int n = port.read(buffer, 1000);
                        if (n > 0 && listener != null) {
                            listener.onData(Arrays.copyOf(buffer, n));
                        }
                    } catch (Exception e) {
                        if (running && listener != null) {
                            listener.onError("USB读取错误: " + e.getMessage());
                        }
                        break;
                    }
                }
            }
        });
        readThread.start();
    }

    @Override
    public void send(byte[] data) throws Exception {
        if (!isConnected()) {
            throw new Exception("USB未连接");
        }
        port.write(data, 1000);
    }

    @Override
    public void disconnect() {
        running = false;

        try {
            if (port != null) port.close();
        } catch (Exception e) {}

        try {
            if (connection != null) connection.close();
        } catch (Exception e) {}

        port = null;
        connection = null;

        if (listener != null) {
            listener.onStatus("USB已断开");
        }
    }
}