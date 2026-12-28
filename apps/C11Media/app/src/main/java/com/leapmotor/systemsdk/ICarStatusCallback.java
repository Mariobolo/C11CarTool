package com.leapmotor.systemsdk;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;
/* loaded from: classes.dex */
public interface ICarStatusCallback extends IInterface {

    /* loaded from: classes.dex */
    public static class Default implements ICarStatusCallback {
        @Override // android.os.IInterface
        public IBinder asBinder() {
            return null;
        }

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

    void onCarShiftCallback(int i) throws RemoteException;

    void onCarSpeedCallback(double d) throws RemoteException;

    void onWheelMusicCallback(int i) throws RemoteException;

    /* loaded from: classes.dex */
    public static abstract class Stub extends Binder implements ICarStatusCallback {
        private static final String DESCRIPTOR = "com.leapmotor.systemsdk.ICarStatusCallback";
        static final int TRANSACTION_onCarShiftCallback = 1;
        static final int TRANSACTION_onCarSpeedCallback = 2;
        static final int TRANSACTION_onWheelMusicCallback = 3;

        @Override // android.os.IInterface
        public IBinder asBinder() {
            return this;
        }

        public Stub() {
            attachInterface(this, DESCRIPTOR);
        }

        public static ICarStatusCallback asInterface(IBinder iBinder) {
            if (iBinder == null) {
                return null;
            }
            IInterface queryLocalInterface = iBinder.queryLocalInterface(DESCRIPTOR);
            if (queryLocalInterface != null && (queryLocalInterface instanceof ICarStatusCallback)) {
                return (ICarStatusCallback) queryLocalInterface;
            }
            return new Proxy(iBinder);
        }

        @Override // android.os.Binder
        public boolean onTransact(int i, Parcel parcel, Parcel parcel2, int i2) throws RemoteException {
            if (i == 1) {
                parcel.enforceInterface(DESCRIPTOR);
                onCarShiftCallback(parcel.readInt());
                parcel2.writeNoException();
                return true;
            } else if (i == 2) {
                parcel.enforceInterface(DESCRIPTOR);
                onCarSpeedCallback(parcel.readDouble());
                parcel2.writeNoException();
                return true;
            } else if (i != 3) {
                if (i == 1598968902) {
                    parcel2.writeString(DESCRIPTOR);
                    return true;
                }
                return super.onTransact(i, parcel, parcel2, i2);
            } else {
                parcel.enforceInterface(DESCRIPTOR);
                onWheelMusicCallback(parcel.readInt());
                parcel2.writeNoException();
                return true;
            }
        }

        /* JADX INFO: Access modifiers changed from: private */
        /* loaded from: classes.dex */
        public static class Proxy implements ICarStatusCallback {
            public static ICarStatusCallback sDefaultImpl;
            private IBinder mRemote;

            public String getInterfaceDescriptor() {
                return Stub.DESCRIPTOR;
            }

            Proxy(IBinder iBinder) {
                this.mRemote = iBinder;
            }

            @Override // android.os.IInterface
            public IBinder asBinder() {
                return this.mRemote;
            }

            @Override // com.leapmotor.systemsdk.ICarStatusCallback
            public void onCarShiftCallback(int i) throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    obtain.writeInt(i);
                    if (!this.mRemote.transact(1, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        Stub.getDefaultImpl().onCarShiftCallback(i);
                    } else {
                        obtain2.readException();
                    }
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }

            @Override // com.leapmotor.systemsdk.ICarStatusCallback
            public void onCarSpeedCallback(double d) throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    obtain.writeDouble(d);
                    if (!this.mRemote.transact(2, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        Stub.getDefaultImpl().onCarSpeedCallback(d);
                    } else {
                        obtain2.readException();
                    }
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }

            @Override // com.leapmotor.systemsdk.ICarStatusCallback
            public void onWheelMusicCallback(int i) throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    obtain.writeInt(i);
                    if (!this.mRemote.transact(3, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        Stub.getDefaultImpl().onWheelMusicCallback(i);
                    } else {
                        obtain2.readException();
                    }
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }
        }

        public static boolean setDefaultImpl(ICarStatusCallback iCarStatusCallback) {
            if (Proxy.sDefaultImpl != null || iCarStatusCallback == null) {
                return false;
            }
            Proxy.sDefaultImpl = iCarStatusCallback;
            return true;
        }

        public static ICarStatusCallback getDefaultImpl() {
            return Proxy.sDefaultImpl;
        }
    }
}
