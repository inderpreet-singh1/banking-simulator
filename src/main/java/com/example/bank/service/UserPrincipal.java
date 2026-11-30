package com.example.bank.service;

import com.example.bank.model.Role;

public final class UserPrincipal {
    private final String username;
    private final Role role;
    private final String customerId;

    public UserPrincipal(String username, Role role) {
        this(username, role, null);
    }

    public UserPrincipal(String username, Role role, String customerId) {
        this.username = username;
        this.role = role;
        this.customerId = customerId;
    }

    public String username() { return username; }
    public Role role() { return role; }
    public String customerId() { return customerId; }
}
