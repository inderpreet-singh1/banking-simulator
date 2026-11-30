package com.example.bank.exception;

public final class InsufficientFundsException extends BankException {
    public InsufficientFundsException(String message) { super(message); }
}
