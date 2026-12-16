package com.lody.virtual.helper.ipcbus;

import com.lody.virtual.client.ipc.ServiceManagerNative;

/**
 * @author Lody
 */
public class IPCSingleton<T> {

    public interface InstanceSupplier<T> {
        T get();
    }

    private final Class<?> ipcClass;
    private final InstanceSupplier<T> supplier;
    private volatile T instance;
    private volatile long observedEpoch = -1L;

    public IPCSingleton(Class<?> ipcClass) {
        this.ipcClass = ipcClass;
        this.supplier = () -> IPCBus.get(ipcClass);
    }

    public IPCSingleton(Class<?> ipcClass, InstanceSupplier<T> customSupplier) {
        this.ipcClass = ipcClass;
        this.supplier = customSupplier != null ? customSupplier : () -> IPCBus.get(ipcClass);
    }

    public T get() {
        long currentEpoch = ServiceManagerNative.getServerEpoch();
        T current = instance;
        if (current == null || observedEpoch != currentEpoch || !IPCBus.isAlive(current)) {
            synchronized (this) {
                currentEpoch = ServiceManagerNative.getServerEpoch();
                current = instance;
                if (current == null || observedEpoch != currentEpoch || !IPCBus.isAlive(current)) {
                    current = supplier.get();
                    instance = current;
                    observedEpoch = currentEpoch;
                }
            }
        }
        return current;
    }

    public void invalidate() {
        synchronized (this) {
            instance = null;
            observedEpoch = -1L;
        }
    }

    public Class<?> getIpcClass() {
        return ipcClass;
    }
}
