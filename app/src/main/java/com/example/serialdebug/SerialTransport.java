package com.example.serialdebug;

public interface SerialTransport {

    interface Listener {
        void onData(byte[] data);
        void onError(String message);
        void onStatus(String message);
    }

    void setListener(Listener listener);

    boolean isConnected();

    // 增加三个参数：数据位、停止位、校验位
    void connect(int baudRate, int dataBits, int stopBits, int parity) throws Exception;

    void disconnect();

    void send(byte[] data) throws Exception;
}