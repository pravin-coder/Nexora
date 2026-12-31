package com.nexora.service;

import com.nexora.config.NexoraProperties;
import com.nexora.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

@Service
public class ConcurrencyControlService {
    private final NexoraProperties properties;
    private final Semaphore uploadSemaphore;
    private final AtomicInteger waitingUploads = new AtomicInteger(0);
    private final AtomicInteger activeUploads = new AtomicInteger(0);
    private final AtomicLong rejectedUploads = new AtomicLong(0);

    public ConcurrencyControlService(NexoraProperties properties) {
        this.properties = properties;
        this.uploadSemaphore = new Semaphore(Math.max(1, properties.getMaxConcurrentUploads()), true);
    }

    public UploadPermit acquireUploadPermit() {
        int waiting = waitingUploads.incrementAndGet();
        if (waiting > properties.getUploadQueueCapacity()) {
            waitingUploads.decrementAndGet();
            rejectedUploads.incrementAndGet();
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Upload queue is full. Please retry shortly.",
                    5
            );
        }

        boolean acquired = false;
        try {
            acquired = uploadSemaphore.tryAcquire(
                    properties.getUploadAcquireTimeoutMs(),
                    TimeUnit.MILLISECONDS
            );
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            waitingUploads.decrementAndGet();
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Upload interrupted. Please retry.", 3);
        }

        waitingUploads.decrementAndGet();
        if (!acquired) {
            rejectedUploads.incrementAndGet();
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Server upload capacity reached. Please retry shortly.",
                    5
            );
        }

        activeUploads.incrementAndGet();
        return new UploadPermit(this);
    }

    private void releasePermit() {
        activeUploads.decrementAndGet();
        uploadSemaphore.release();
    }

    public int getActiveUploads() {
        return activeUploads.get();
    }

    public int getMaxConcurrentUploads() {
        return properties.getMaxConcurrentUploads();
    }

    public int getWaitingUploads() {
        return waitingUploads.get();
    }

    public long getRejectedUploads() {
        return rejectedUploads.get();
    }

    public static class UploadPermit implements AutoCloseable {
        private final ConcurrencyControlService service;
        private boolean closed = false;

        private UploadPermit(ConcurrencyControlService service) {
            this.service = service;
        }

        @Override
        public void close() {
            if (!closed) {
                closed = true;
                service.releasePermit();
            }
        }
    }
}
