// SPDX-License-Identifier: GPL-3.0-only
package io.github.xelorr.apitorwasd.core;

/** Подключённый робот: BLE на телефоне или заглушка --simulate. Методы блокирующие. */
public interface Robot {
    boolean isConnected();

    String address();

    /** Отправить кадр (с заголовком 55 AA); бросает исключение при разрыве связи. */
    void send(byte[] frame) throws Exception;

    void disconnect();

    /** События от робота: уведомления (заряд) и разрыв связи. */
    interface Listener {
        void onNotify(byte[] frame);

        void onDisconnected(Robot robot, String reason);
    }

    /** Как найти и подключить робота (BLE на Android, заглушка в тестах). */
    interface Transport {
        /** Одно сканирование: {адрес, имя} первого подходящего робота или null. */
        String[] scanOnce(String product, double timeout) throws Exception;

        /** Подключиться, подписаться на уведомления и отправить авторизацию. */
        Robot connect(String address, String product, double timeout, Listener listener) throws Exception;
    }
}
