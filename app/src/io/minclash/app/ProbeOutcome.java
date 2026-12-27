package io.minclash.app;

import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Only the verified delay endpoint can supply negative evidence. */
record ProbeOutcome(Kind kind, int delayMs) {
    enum Kind { SUCCESS, TIMEOUT, FAILED, UNKNOWN }
    static final ProbeOutcome UNKNOWN = new ProbeOutcome(Kind.UNKNOWN, 0);
    private static final Pattern DELAY = Pattern.compile("\\s*\\{\\s*\"delay\"\\s*:\\s*([1-9][0-9]*)\\s*\\}\\s*");
    private static final Pattern MESSAGE = Pattern.compile("\\s*\\{\\s*\"message\"\\s*:\\s*\"([a-zA-Z ]+)\"\\s*\\}\\s*");

    static ProbeOutcome delay(int ms) {
        return ms > 0 ? new ProbeOutcome(Kind.SUCCESS, ms) : UNKNOWN;
    }

    static ProbeOutcome parse(String reply, boolean verifiedEndpoint) {
        try {
            var response = ControlResponse.measurement(reply);
            if (response.code() == 200) {
                Matcher value = DELAY.matcher(response.body());
                return value.matches() ? delay(Integer.parseInt(value.group(1))) : UNKNOWN;
            }
            Matcher message = MESSAGE.matcher(response.body());
            if (verifiedEndpoint && message.matches()) {
                if (response.code() == 504 && message.group(1).equals("Timeout"))
                    return new ProbeOutcome(Kind.TIMEOUT, 0);
                if (response.code() == 503 && message.group(1).equals("An error occurred in the delay test"))
                    return new ProbeOutcome(Kind.FAILED, 0);
            }
        } catch (IOException | NumberFormatException invalid) { }
        return UNKNOWN;
    }
}
