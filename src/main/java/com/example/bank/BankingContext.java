package com.example.bank;

import com.example.bank.db.Database;
import com.example.bank.model.Role;
import com.example.bank.service.AuthService;
import com.example.bank.service.BankingService;

/** Shared application services used by the console, web, and desktop interfaces. */
public record BankingContext(Database database, AuthService auth, BankingService banking) {
    public static BankingContext open() {
        Database database = Database.configured();
        database.initialize();
        AuthService auth = new AuthService(database);

        String adminPassword = System.getenv("BANK_ADMIN_PASSWORD");
        String requireAdminPassword = System.getenv("BANK_REQUIRE_ADMIN_PASSWORD");
        if (requireAdminPassword != null && !requireAdminPassword.equalsIgnoreCase("true") && !requireAdminPassword.equalsIgnoreCase("false"))
            throw new IllegalArgumentException("BANK_REQUIRE_ADMIN_PASSWORD must be true or false.");
        if ("true".equalsIgnoreCase(requireAdminPassword) && (adminPassword == null || adminPassword.isBlank()))
            throw new IllegalStateException("BANK_ADMIN_PASSWORD must be set when BANK_REQUIRE_ADMIN_PASSWORD=true.");
        if (adminPassword == null) {
            adminPassword = "Admin!2026!x";
            auth.seedIfMissing("admin", adminPassword.toCharArray(), Role.ADMIN);
            if (auth.passwordMatches("admin", adminPassword.toCharArray()))
                System.err.println("WARNING: The published demo admin password is active; change it before exposing this application.");
        } else {
            auth.seedOrUpdate("admin", adminPassword.toCharArray(), Role.ADMIN);
        }

        String demoPassword = System.getenv("BANK_DEMO_PASSWORD");
        if (demoPassword == null) auth.seedIfMissing("demo", "Customer!2026".toCharArray(), Role.CUSTOMER);
        else auth.seedOrUpdate("demo", demoPassword.toCharArray(), Role.CUSTOMER);

        return new BankingContext(database, auth, new BankingService(database));
    }
}
