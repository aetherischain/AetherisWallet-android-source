package com.breadwallet.tools.util;

import java.util.regex.Pattern;

public class TrustedNode {
    private static final Pattern HOSTNAME_PATTERN =
        Pattern.compile("^(?=.{1,253}$)[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*$");

    public static String getNodeHost(String input) {
        if (input == null) return "";
        if (input.contains(":")) {
            return input.split(":")[0].trim();
        }
        return input.trim();
    }

    public static int getNodePort(String input) {
        int port = 0;
        if (input != null && input.contains(":")) {
            try {
                port = Integer.parseInt(input.split(":")[1].trim());
            } catch (Exception ignored) {
            }
        }
        return port;
    }

    public static boolean isValid(String input) {
        try {
            if (input == null || input.trim().isEmpty()) return false;
            String trimmed = input.trim();
            String host;
            if (trimmed.contains(":")) {
                String[] pieces = trimmed.split(":");
                if (pieces.length != 2) return false;
                host = pieces[0].trim();
                int port = Integer.parseInt(pieces[1].trim());
                if (port <= 0 || port > 65535) return false;
            } else {
                host = trimmed;
            }
            if (host.isEmpty()) return false;

            String[] nums = host.split("\\.");
            if (nums.length == 4) {
                boolean allDigits = true;
                for (String num : nums) {
                    if (num.isEmpty()) {
                        allDigits = false;
                        break;
                    }
                    for (int j = 0; j < num.length(); j++) {
                        if (!Character.isDigit(num.charAt(j))) {
                            allDigits = false;
                            break;
                        }
                    }
                    if (!allDigits) break;
                    int slice = Integer.parseInt(num);
                    if (slice < 0 || slice > 255) return false;
                }
                if (allDigits) return true;
            }

            return HOSTNAME_PATTERN.matcher(host).matches();
        } catch (Exception e) {
            return false;
        }
    }
}
