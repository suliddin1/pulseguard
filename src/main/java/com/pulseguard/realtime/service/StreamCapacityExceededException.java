package com.pulseguard.realtime.service;

public class StreamCapacityExceededException extends RuntimeException {

    public StreamCapacityExceededException(String message) {
        super(message);
    }
}
