package org.server.scrcpy;


import android.util.Log;

import org.server.scrcpy.model.ByteUtils;
import org.server.scrcpy.model.CommandPacket;
import org.server.scrcpy.model.ControlPacket;
import org.server.scrcpy.model.MediaPacket;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;

public final class DroidConnection implements Closeable {


    private final Socket socket;
    private OutputStream outputStream;
    private DataInputStream inputStream;

    private DroidConnection(Socket socket) throws IOException {
        this.socket = socket;

        inputStream = new DataInputStream(socket.getInputStream());
        outputStream = socket.getOutputStream();
    }


    private static Socket listenAndAccept() throws IOException {
        ServerSocket serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        // adb forward connects to the device-local loopback. Do not expose this
        // unauthenticated control/media socket to every interface on the Wi-Fi LAN.
        serverSocket.bind(new java.net.InetSocketAddress("127.0.0.1", 7007));
        serverSocket.setSoTimeout(30_000);
        try {
            Socket accepted = serverSocket.accept();
            accepted.setTcpNoDelay(true);
            accepted.setKeepAlive(true);
            return accepted;
        } finally {
            serverSocket.close();
        }
    }

    public static DroidConnection open(String ip) throws IOException {

        Socket socket = listenAndAccept();
        DroidConnection connection = null;
//        if (socket.getInetAddress().toString().equals(ip)) {
//            connection = new DroidConnection(socket);
//        }
        if (!socket.getInetAddress().isLoopbackAddress()) {
            Ln.w("ADB-forwarded scrcpy client is not loopback: " + socket.getInetAddress());
        }
        if (socket.isConnected() && !socket.isClosed()) {
            connection = new DroidConnection(socket);
        }
        return connection;
    }

    public void close() throws IOException {
        try {
            socket.shutdownInput();
        } catch (IOException ignored) {
            // The peer may already have closed the session.
        }
        try {
            socket.shutdownOutput();
        } catch (IOException ignored) {
            // The peer may already have closed the session.
        }
        socket.close();
    }

    public OutputStream getOutputStream() {
        return outputStream;
    }


    /**
     *
     * @return
     * @throws IOException
     */
    public MediaPacket NewReceiveEvent() throws IOException {

        byte[] packetSize = new byte[4];
        inputStream.readFully(packetSize, 0, packetSize.length);

        int size = ByteUtils.bytesToInt(packetSize);

        if (size > 4 * 1024 * 1024) {  // 如果单个数据包大于 4m ，直接断开连接
            throw new EOFException("Event controller socket closed");
        }
        byte[] packet = new byte[size];
        inputStream.readFully(packet, 0, size);

        MediaPacket.Type type = MediaPacket.Type.getType(packet[0]);
        switch (type) {
            case CONTROL:
                return new ControlPacket().fromArray(packet);
            case COMMAND:
                return new CommandPacket().fromArray(packet);
        }


//        byte[] buf = new byte[20];
//        int n = inputStream.read(buf, 0, 20);
//        if (n == -1) {
//            throw new EOFException("Event controller socket closed");
//        }
//
//        final int[] array = new int[buf.length / 4];
//        for (int i = 0; i < array.length; i++)
//            array[i] = (((int) (buf[i * 4]) << 24) & 0xFF000000) |
//                    (((int) (buf[i * 4 + 1]) << 16) & 0xFF0000) |
//                    (((int) (buf[i * 4 + 2]) << 8) & 0xFF00) |
//                    ((int) (buf[i * 4 + 3]) & 0xFF);
//        return array;


        return null;

    }

}

