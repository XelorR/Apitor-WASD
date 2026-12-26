// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.core;

/** Режим симуляции: печатает кадры, которые ушли бы роботу, вместо Bluetooth. */
public final class SimRobot implements Robot {
    public interface Echo {
        void line(String text);
    }

    private volatile boolean connected = true;
    private final Echo echo;

    public SimRobot(Echo echo) {
        this.echo = echo;
    }

    @Override public boolean isConnected() { return connected; }

    @Override public String address() { return "SIM"; }

    @Override public void send(byte[] frame) {
        echo.line("  [sim] -> " + Protocol.hex(frame));
    }

    @Override public void disconnect() { connected = false; }
}
