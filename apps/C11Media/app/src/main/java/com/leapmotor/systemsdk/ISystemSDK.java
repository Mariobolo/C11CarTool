package com.leapmotor.systemsdk;

import android.os.Binder;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.os.RemoteException;
import com.leapmotor.systemsdk.ICarStatusCallback;
/* loaded from: classes.dex */
public interface ISystemSDK extends IInterface {

    /* loaded from: classes.dex */
    public static class Default implements ISystemSDK {
        @Override // android.os.IInterface
        public IBinder asBinder() {
            return null;
        }

        @Override // com.leapmotor.systemsdk.ISystemSDK
        public boolean closeKtvPlay() throws RemoteException {
            return false;
        }

        @Override // com.leapmotor.systemsdk.ISystemSDK
        public boolean closeLogServer() throws RemoteException {
            return false;
        }

        @Override // com.leapmotor.systemsdk.ISystemSDK
        public String getAddress() throws RemoteException {
            return null;
        }

        @Override // com.leapmotor.systemsdk.ISystemSDK
        public int getAudioConfig() throws RemoteException {
            return 0;
        }

        @Override // com.leapmotor.systemsdk.ISystemSDK
        public int getCarModel() throws RemoteException {
            return 0;
        }

        @Override // com.leapmotor.systemsdk.ISystemSDK
        public int getHardwareAudioConfig() throws RemoteException {
            return 0;
        }

        @Override // com.leapmotor.systemsdk.ISystemSDK
        public String getLocation() throws RemoteException {
            return null;
        }

        @Override // com.leapmotor.systemsdk.ISystemSDK
        public String getVinCode() throws RemoteException {
            return null;
        }

        @Override // com.leapmotor.systemsdk.ISystemSDK
        public String getVmosWhiteAppList() throws RemoteException {
            return null;
        }

        @Override // com.leapmotor.systemsdk.ISystemSDK
        public boolean isKtvPlaying() throws RemoteException {
            return false;
        }

        @Override // com.leapmotor.systemsdk.ISystemSDK
        public boolean isLogEnable() throws RemoteException {
            return false;
        }

        @Override // com.leapmotor.systemsdk.ISystemSDK
        public boolean openKtvPlay() throws RemoteException {
            return false;
        }

        @Override // com.leapmotor.systemsdk.ISystemSDK
        public boolean openLogServer() throws RemoteException {
            return false;
        }

        @Override // com.leapmotor.systemsdk.ISystemSDK
        public void regCarStatusCallback(ICarStatusCallback iCarStatusCallback) throws RemoteException {
        }

        @Override // com.leapmotor.systemsdk.ISystemSDK
        public void setAddress(String str) throws RemoteException {
        }

        @Override // com.leapmotor.systemsdk.ISystemSDK
        public void setLocation(String str) throws RemoteException {
        }

        @Override // com.leapmotor.systemsdk.ISystemSDK
        public void unRegCarStatusCallback(ICarStatusCallback iCarStatusCallback) throws RemoteException {
        }
    }

    boolean closeKtvPlay() throws RemoteException;

    boolean closeLogServer() throws RemoteException;

    String getAddress() throws RemoteException;

    int getAudioConfig() throws RemoteException;

    int getCarModel() throws RemoteException;

    int getHardwareAudioConfig() throws RemoteException;

    String getLocation() throws RemoteException;

    String getVinCode() throws RemoteException;

    String getVmosWhiteAppList() throws RemoteException;

    boolean isKtvPlaying() throws RemoteException;

    boolean isLogEnable() throws RemoteException;

    boolean openKtvPlay() throws RemoteException;

    boolean openLogServer() throws RemoteException;

    void regCarStatusCallback(ICarStatusCallback iCarStatusCallback) throws RemoteException;

    void setAddress(String str) throws RemoteException;

    void setLocation(String str) throws RemoteException;

    void unRegCarStatusCallback(ICarStatusCallback iCarStatusCallback) throws RemoteException;

    /* loaded from: classes.dex */
    public static abstract class Stub extends Binder implements ISystemSDK {
        private static final String DESCRIPTOR = "com.leapmotor.systemsdk.ISystemSDK";
        static final int TRANSACTION_closeKtvPlay = 3;
        static final int TRANSACTION_closeLogServer = 6;
        static final int TRANSACTION_getAddress = 15;
        static final int TRANSACTION_getAudioConfig = 10;
        static final int TRANSACTION_getCarModel = 11;
        static final int TRANSACTION_getHardwareAudioConfig = 16;
        static final int TRANSACTION_getLocation = 13;
        static final int TRANSACTION_getVinCode = 1;
        static final int TRANSACTION_getVmosWhiteAppList = 17;
        static final int TRANSACTION_isKtvPlaying = 4;
        static final int TRANSACTION_isLogEnable = 7;
        static final int TRANSACTION_openKtvPlay = 2;
        static final int TRANSACTION_openLogServer = 5;
        static final int TRANSACTION_regCarStatusCallback = 8;
        static final int TRANSACTION_setAddress = 14;
        static final int TRANSACTION_setLocation = 12;
        static final int TRANSACTION_unRegCarStatusCallback = 9;

        @Override // android.os.IInterface
        public IBinder asBinder() {
            return this;
        }

        public Stub() {
            attachInterface(this, DESCRIPTOR);
        }

        public static ISystemSDK asInterface(IBinder iBinder) {
            if (iBinder == null) {
                return null;
            }
            IInterface queryLocalInterface = iBinder.queryLocalInterface(DESCRIPTOR);
            if (queryLocalInterface != null && (queryLocalInterface instanceof ISystemSDK)) {
                return (ISystemSDK) queryLocalInterface;
            }
            return new Proxy(iBinder);
        }

        @Override // android.os.Binder
        public boolean onTransact(int i, Parcel parcel, Parcel parcel2, int i2) throws RemoteException {
            if (i == 1598968902) {
                parcel2.writeString(DESCRIPTOR);
                return true;
            }
            switch (i) {
                case 1:
                    parcel.enforceInterface(DESCRIPTOR);
                    String vinCode = getVinCode();
                    parcel2.writeNoException();
                    parcel2.writeString(vinCode);
                    return true;
                case 2:
                    parcel.enforceInterface(DESCRIPTOR);
                    boolean openKtvPlay = openKtvPlay();
                    parcel2.writeNoException();
                    parcel2.writeInt(openKtvPlay ? 1 : 0);
                    return true;
                case 3:
                    parcel.enforceInterface(DESCRIPTOR);
                    boolean closeKtvPlay = closeKtvPlay();
                    parcel2.writeNoException();
                    parcel2.writeInt(closeKtvPlay ? 1 : 0);
                    return true;
                case 4:
                    parcel.enforceInterface(DESCRIPTOR);
                    boolean isKtvPlaying = isKtvPlaying();
                    parcel2.writeNoException();
                    parcel2.writeInt(isKtvPlaying ? 1 : 0);
                    return true;
                case 5:
                    parcel.enforceInterface(DESCRIPTOR);
                    boolean openLogServer = openLogServer();
                    parcel2.writeNoException();
                    parcel2.writeInt(openLogServer ? 1 : 0);
                    return true;
                case 6:
                    parcel.enforceInterface(DESCRIPTOR);
                    boolean closeLogServer = closeLogServer();
                    parcel2.writeNoException();
                    parcel2.writeInt(closeLogServer ? 1 : 0);
                    return true;
                case 7:
                    parcel.enforceInterface(DESCRIPTOR);
                    boolean isLogEnable = isLogEnable();
                    parcel2.writeNoException();
                    parcel2.writeInt(isLogEnable ? 1 : 0);
                    return true;
                case 8:
                    parcel.enforceInterface(DESCRIPTOR);
                    regCarStatusCallback(ICarStatusCallback.Stub.asInterface(parcel.readStrongBinder()));
                    parcel2.writeNoException();
                    return true;
                case 9:
                    parcel.enforceInterface(DESCRIPTOR);
                    unRegCarStatusCallback(ICarStatusCallback.Stub.asInterface(parcel.readStrongBinder()));
                    parcel2.writeNoException();
                    return true;
                case 10:
                    parcel.enforceInterface(DESCRIPTOR);
                    int audioConfig = getAudioConfig();
                    parcel2.writeNoException();
                    parcel2.writeInt(audioConfig);
                    return true;
                case 11:
                    parcel.enforceInterface(DESCRIPTOR);
                    int carModel = getCarModel();
                    parcel2.writeNoException();
                    parcel2.writeInt(carModel);
                    return true;
                case 12:
                    parcel.enforceInterface(DESCRIPTOR);
                    setLocation(parcel.readString());
                    parcel2.writeNoException();
                    return true;
                case 13:
                    parcel.enforceInterface(DESCRIPTOR);
                    String location = getLocation();
                    parcel2.writeNoException();
                    parcel2.writeString(location);
                    return true;
                case 14:
                    parcel.enforceInterface(DESCRIPTOR);
                    setAddress(parcel.readString());
                    parcel2.writeNoException();
                    return true;
                case 15:
                    parcel.enforceInterface(DESCRIPTOR);
                    String address = getAddress();
                    parcel2.writeNoException();
                    parcel2.writeString(address);
                    return true;
                case 16:
                    parcel.enforceInterface(DESCRIPTOR);
                    int hardwareAudioConfig = getHardwareAudioConfig();
                    parcel2.writeNoException();
                    parcel2.writeInt(hardwareAudioConfig);
                    return true;
                case 17:
                    parcel.enforceInterface(DESCRIPTOR);
                    String vmosWhiteAppList = getVmosWhiteAppList();
                    parcel2.writeNoException();
                    parcel2.writeString(vmosWhiteAppList);
                    return true;
                default:
                    return super.onTransact(i, parcel, parcel2, i2);
            }
        }

        /* JADX INFO: Access modifiers changed from: private */
        /* loaded from: classes.dex */
        public static class Proxy implements ISystemSDK {
            public static ISystemSDK sDefaultImpl;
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

            @Override // com.leapmotor.systemsdk.ISystemSDK
            public String getVinCode() throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    if (!this.mRemote.transact(1, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        return Stub.getDefaultImpl().getVinCode();
                    }
                    obtain2.readException();
                    return obtain2.readString();
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }

            @Override // com.leapmotor.systemsdk.ISystemSDK
            public boolean openKtvPlay() throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    if (!this.mRemote.transact(2, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        return Stub.getDefaultImpl().openKtvPlay();
                    }
                    obtain2.readException();
                    return obtain2.readInt() != 0;
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }

            @Override // com.leapmotor.systemsdk.ISystemSDK
            public boolean closeKtvPlay() throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    if (!this.mRemote.transact(3, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        return Stub.getDefaultImpl().closeKtvPlay();
                    }
                    obtain2.readException();
                    return obtain2.readInt() != 0;
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }

            @Override // com.leapmotor.systemsdk.ISystemSDK
            public boolean isKtvPlaying() throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    if (!this.mRemote.transact(4, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        return Stub.getDefaultImpl().isKtvPlaying();
                    }
                    obtain2.readException();
                    return obtain2.readInt() != 0;
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }

            @Override // com.leapmotor.systemsdk.ISystemSDK
            public boolean openLogServer() throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    if (!this.mRemote.transact(5, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        return Stub.getDefaultImpl().openLogServer();
                    }
                    obtain2.readException();
                    return obtain2.readInt() != 0;
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }

            @Override // com.leapmotor.systemsdk.ISystemSDK
            public boolean closeLogServer() throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    if (!this.mRemote.transact(6, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        return Stub.getDefaultImpl().closeLogServer();
                    }
                    obtain2.readException();
                    return obtain2.readInt() != 0;
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }

            @Override // com.leapmotor.systemsdk.ISystemSDK
            public boolean isLogEnable() throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    if (!this.mRemote.transact(7, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        return Stub.getDefaultImpl().isLogEnable();
                    }
                    obtain2.readException();
                    return obtain2.readInt() != 0;
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }

            @Override // com.leapmotor.systemsdk.ISystemSDK
            public void regCarStatusCallback(ICarStatusCallback iCarStatusCallback) throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    obtain.writeStrongBinder(iCarStatusCallback != null ? iCarStatusCallback.asBinder() : null);
                    if (!this.mRemote.transact(8, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        Stub.getDefaultImpl().regCarStatusCallback(iCarStatusCallback);
                    } else {
                        obtain2.readException();
                    }
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }

            @Override // com.leapmotor.systemsdk.ISystemSDK
            public void unRegCarStatusCallback(ICarStatusCallback iCarStatusCallback) throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    obtain.writeStrongBinder(iCarStatusCallback != null ? iCarStatusCallback.asBinder() : null);
                    if (!this.mRemote.transact(9, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        Stub.getDefaultImpl().unRegCarStatusCallback(iCarStatusCallback);
                    } else {
                        obtain2.readException();
                    }
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }

            @Override // com.leapmotor.systemsdk.ISystemSDK
            public int getAudioConfig() throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    if (!this.mRemote.transact(10, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        return Stub.getDefaultImpl().getAudioConfig();
                    }
                    obtain2.readException();
                    return obtain2.readInt();
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }

            @Override // com.leapmotor.systemsdk.ISystemSDK
            public int getCarModel() throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    if (!this.mRemote.transact(11, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        return Stub.getDefaultImpl().getCarModel();
                    }
                    obtain2.readException();
                    return obtain2.readInt();
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }

            @Override // com.leapmotor.systemsdk.ISystemSDK
            public void setLocation(String str) throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    obtain.writeString(str);
                    if (!this.mRemote.transact(12, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        Stub.getDefaultImpl().setLocation(str);
                    } else {
                        obtain2.readException();
                    }
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }

            @Override // com.leapmotor.systemsdk.ISystemSDK
            public String getLocation() throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    if (!this.mRemote.transact(13, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        return Stub.getDefaultImpl().getLocation();
                    }
                    obtain2.readException();
                    return obtain2.readString();
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }

            @Override // com.leapmotor.systemsdk.ISystemSDK
            public void setAddress(String str) throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    obtain.writeString(str);
                    if (!this.mRemote.transact(14, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        Stub.getDefaultImpl().setAddress(str);
                    } else {
                        obtain2.readException();
                    }
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }

            @Override // com.leapmotor.systemsdk.ISystemSDK
            public String getAddress() throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    if (!this.mRemote.transact(15, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        return Stub.getDefaultImpl().getAddress();
                    }
                    obtain2.readException();
                    return obtain2.readString();
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }

            @Override // com.leapmotor.systemsdk.ISystemSDK
            public int getHardwareAudioConfig() throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    if (!this.mRemote.transact(16, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        return Stub.getDefaultImpl().getHardwareAudioConfig();
                    }
                    obtain2.readException();
                    return obtain2.readInt();
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }

            @Override // com.leapmotor.systemsdk.ISystemSDK
            public String getVmosWhiteAppList() throws RemoteException {
                Parcel obtain = Parcel.obtain();
                Parcel obtain2 = Parcel.obtain();
                try {
                    obtain.writeInterfaceToken(Stub.DESCRIPTOR);
                    if (!this.mRemote.transact(17, obtain, obtain2, 0) && Stub.getDefaultImpl() != null) {
                        return Stub.getDefaultImpl().getVmosWhiteAppList();
                    }
                    obtain2.readException();
                    return obtain2.readString();
                } finally {
                    obtain2.recycle();
                    obtain.recycle();
                }
            }
        }

        public static boolean setDefaultImpl(ISystemSDK iSystemSDK) {
            if (Proxy.sDefaultImpl != null || iSystemSDK == null) {
                return false;
            }
            Proxy.sDefaultImpl = iSystemSDK;
            return true;
        }

        public static ISystemSDK getDefaultImpl() {
            return Proxy.sDefaultImpl;
        }
    }
}
