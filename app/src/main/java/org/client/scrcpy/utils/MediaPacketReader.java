package org.client.scrcpy.utils;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Reads length-prefixed media frames away from the UI/control loop.
 * The bounded queue preserves packet order while preventing unbounded memory growth.
 */
public final class MediaPacketReader {
    private static final int MIN_PACKET_SIZE = 10;
    private static final int MAX_PACKET_SIZE = 4 * 1024 * 1024;
    private static final int QUEUE_CAPACITY = 3;

    private final DataInputStream input;
    private final ArrayBlockingQueue<byte[]> packets = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private volatile boolean running;
    private volatile IOException failure;
    private Thread worker;

    public MediaPacketReader(DataInputStream input) {
        if (input == null) throw new IllegalArgumentException("input == null");
        this.input = input;
    }

    public synchronized void start() {
        if (worker != null) return;
        running = true;
        worker = new Thread(this::readLoop, "KiwaMirror-MediaReader");
        worker.setDaemon(true);
        worker.start();
    }

    public byte[] poll() {
        return packets.poll();
    }

    public IOException getFailure() {
        return failure;
    }

    public synchronized void stop() {
        running = false;
        Thread current = worker;
        if (current == null) return;
        current.interrupt();
        try {
            input.close();
        } catch (IOException ignored) {
        }
        try {
            current.join(300);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        worker = null;
        packets.clear();
    }

    private void readLoop() {
        try {
            while (running) {
                byte[] packet = readPacket(input);
                packets.put(packet);
            }
        } catch (InterruptedException e) {
            if (running) {
                Thread.currentThread().interrupt();
                failure = new IOException("Media packet reader interrupted", e);
            }
        } catch (IOException e) {
            if (running) failure = e;
        } finally {
            running = false;
        }
    }

    static byte[] readPacket(DataInputStream input) throws IOException {
        byte[] header = new byte[4];
        input.readFully(header);
        int size = ((header[0] & 0xff) << 24)
                | ((header[1] & 0xff) << 16)
                | ((header[2] & 0xff) << 8)
                | (header[3] & 0xff);
        if (size < MIN_PACKET_SIZE || size > MAX_PACKET_SIZE) {
            throw new IOException("Invalid media packet length: " + size);
        }
        byte[] packet = new byte[size];
        input.readFully(packet);
        return packet;
    }
}
