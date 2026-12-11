package io.softa.starter.user.service.impl;

import java.security.SecureRandom;

/**
 * Generates the password an administrator hands to someone: twelve random characters in three
 * groups of four, for example {@code K7mP-9xQ2-RtW4}.
 *
 * <p>The hyphens are part of the password — what is shown is what is typed. Characters that are
 * easily mistaken for one another when read off a screen or a slip of paper (0 and O, 1, l and I)
 * are left out, which costs a little of each character and nothing that matters: twelve characters
 * of this alphabet are about 69 bits.
 */
final class InitialPasswords {

    private static final String ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZabcdefghjkmnpqrstuvwxyz23456789";
    private static final int GROUPS = 3;
    private static final int GROUP_LENGTH = 4;
    private static final SecureRandom RANDOM = new SecureRandom();

    private InitialPasswords() {
    }

    static String generate() {
        StringBuilder password = new StringBuilder(GROUPS * GROUP_LENGTH + GROUPS - 1);
        for (int group = 0; group < GROUPS; group++) {
            if (group > 0) {
                password.append('-');
            }
            for (int i = 0; i < GROUP_LENGTH; i++) {
                password.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
            }
        }
        return password.toString();
    }
}
