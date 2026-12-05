package com.wirelessalien.zipxtract.privileged;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;

interface IAndroidDataService {
    @nullable Bundle stat(String path) = 1;
    ParcelFileDescriptor list(String path) = 2;
    ParcelFileDescriptor open(String path, String mode) = 3;
    void mkdir(String path) = 4;
    void delete(String path) = 5;
    void rename(String source, String target, boolean replace) = 6;
    void setTimes(String path, long modifiedSeconds, long modifiedNanos, long accessedSeconds, long accessedNanos) = 7;
    void destroy() = 16777114;
}
