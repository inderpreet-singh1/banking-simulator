package com.example.bank.exception;

/** Signals an idempotency key reused for a different or previously failed request. */
public final class IdempotencyConflictException extends BankException {
    public IdempotencyConflictException(String message) { super(message); }
}
