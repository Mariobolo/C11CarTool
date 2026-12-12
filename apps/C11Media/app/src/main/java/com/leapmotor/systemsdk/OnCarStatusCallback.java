package com.leapmotor.systemsdk;

import android.os.RemoteException;
import com.leapmotor.systemsdk.ICarStatusCallback;
/* loaded from: classes.dex */
public class OnCarStatusCallback extends ICarStatusCallback.Stub {
    @Override // com.leapmotor.systemsdk.ICarStatusCallback
    public void onCarShiftCallback(int i) throws RemoteException {
    }

    @Override // com.leapmotor.systemsdk.ICarStatusCallback
    public void onCarSpeedCallback(double d) throws RemoteException {
    }

    @Override // com.leapmotor.systemsdk.ICarStatusCallback
    public void onWheelMusicCallback(int i) throws RemoteException {
    }
}
