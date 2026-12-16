package com.example.serialdebug;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.UUID;

public class BluetoothSppTransport implements SerialTransport {

    private static final UUID SPP_UUID =
            UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private final BluetoothDevice device;

    private BluetoothSocket socket;
    private InputStream input;
    private OutputStream output;
    private volatile boolean running = false;
    private Thread readThread;
    private Listener listener;

    public BluetoothSppTransport(BluetoothDevice device) {
        this.device = device;
    }

    @Override
    public void setListener(Listener listener) {
        this.listener = listener;
    }

    @Override
    public boolean isConnected() {
        return running && socket != null && socket.isConnected();
    }

    @Override
    public void connect(int baudRate, int dataBits, int stopBits, int parity) throws Exception {
        // 蓝牙不需要设置这些硬件参数，直接建立连接
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter != null) {
            adapter.cancelDiscovery();
        }

        socket = device.createRfcommSocketToServiceRecord(SPP_UUID);
        socket.connect();

        input = socket.getInputStream();
        output = socket.getOutputStream();

        running = true;
        startReadThread();

        if (listener != null) {
            listener.onStatus("蓝牙串口已连接: " + device.getName());
        }
    }

    private void startReadThread() {
        readThread = new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] buffer = new byte[256];
                while (running) {
                    try {
                        int n = input.read(buffer);
                        if (n > 0 && listener != null) {
                            listener.onData(Arrays.copyOf(buffer, n));
                        } else {
                            break;
                        }
                    } catch (Exception e) {
                        if (running && listener != null) {
                            listener.onError("蓝牙读取错误: " + e.getMessage());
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
            throw new Exception("蓝牙未连接");
        }
        output.write(data);
        output.flush();
    }

    @Override
    public void disconnect() {
        running = false;
        try { if (input != null) input.close(); } catch (Exception e) {}
        try { if (output != null) output.close(); } catch (Exception e) {}
        try { if (socket != null) socket.close(); } catch (Exception e) {}

        input = null;
        output = null;
        socket = null;

        if (listener != null) {
            listener.onStatus("蓝牙已断开");
        }
    }
}