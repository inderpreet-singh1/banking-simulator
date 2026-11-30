package com.example.bank.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;

public record CustomerKyc(
        String customerId,
        String username,
        String fullName,
        LocalDate dob,
        String email,
        String mobile,
        boolean mobileVerified,
        String address,
        boolean hasForm60,
        String panNumber,
        String panName,
        String panStatus,
        String ckycId,
        String aadhaarLast4,
        boolean aadhaarConsent,
        String aadhaarStatus,
        String kycMode,
        String kycStatus,
        Instant createdAt,
        Instant updatedAt
) {
    public static final String PAN_REGEX = "^[A-Z]{5}[0-9]{4}[A-Z]$";
    public static final String MOBILE_REGEX = "^(\\+?91[\\-\\s]?)?[6-9]\\d{9}$";
    public static final String CKYC_REGEX = "^[a-zA-Z0-9]{14}$";

    public static boolean isValidPan(String pan) {
        if (pan == null) return false;
        return pan.trim().toUpperCase(Locale.ROOT).matches(PAN_REGEX);
    }

    public static boolean isValidMobile(String mobile) {
        if (mobile == null) return false;
        String clean = mobile.replaceAll("[\\s\\-]", "");
        return clean.matches(MOBILE_REGEX);
    }

    public static String normalizePan(String pan) {
        if (pan == null) return null;
        String trimmed = pan.trim().toUpperCase(Locale.ROOT);
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static String maskPan(String pan) {
        if (pan == null || pan.isBlank()) return "Form 60 (No PAN)";
        String clean = pan.trim().toUpperCase(Locale.ROOT);
        if (clean.length() == 10) {
            return "••••••" + clean.substring(5);
        }
        return "••••••••";
    }

    public static String maskAadhaar(String last4) {
        if (last4 == null || last4.isBlank()) return "Not Linked";
        return "••••-••••-" + last4.trim();
    }

    public static String maskMobile(String mobile) {
        if (mobile == null || mobile.isBlank()) return "Not Provided";
        String clean = mobile.replaceAll("[^0-9]", "");
        if (clean.length() >= 10) {
            String last4 = clean.substring(clean.length() - 4);
            return "+91 ••••• •" + last4;
        }
        return mobile;
    }
}
