package com.example.bank.service;

import com.example.bank.model.Role;

public final class UserPrincipal {
    private final String username;
    private final Role role;

    UserPrincipal(String username, Role role) {
        this.username = username;
        this.role = role;
    }

    public String username() { return username; }
    public Role role() { return role; }
}
