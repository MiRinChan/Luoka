package io.github.libreluoka.server;

import android.os.ParcelFileDescriptor;

import java.io.Closeable;
import java.io.IOException;

final class RishPty implements Closeable {
    private final ParcelFileDescriptor master;
    private final String slavePath;

    private static native String nativelyCreate(int[] masterFd) throws IOException;
    private static native void nativelyResize(int masterFd, long packedSize) throws IOException;

    RishPty() throws IOException {
        NativeLibrary.ensureLoaded();
        int[] masterFd = {-1};
        String path = nativelyCreate(masterFd);
        if (path == null || path.isEmpty() || masterFd[0] < 0) {
            if (masterFd[0] >= 0) ParcelFileDescriptor.adoptFd(masterFd[0]).close();
            throw new IOException("native PTY creation returned invalid state");
        }
        master = ParcelFileDescriptor.adoptFd(masterFd[0]);
        slavePath = path;
    }

    String slavePath() { return slavePath; }

    ParcelFileDescriptor duplicateMaster() throws IOException {
        return ParcelFileDescriptor.dup(master.getFileDescriptor());
    }

    void resize(long packedSize) throws IOException {
        nativelyResize(master.getFd(), packedSize);
    }

    @Override public void close() throws IOException { master.close(); }
}
