package org.client.scrcpy.utils;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;

public class AdbHelperTest {
    @Test
    public void parsesWhitespaceSeparatedArguments() {
        assertEquals(Arrays.asList("pair", "192.168.1.20:37185", "123456"),
                AdbHelper.parseCommandArgs("pair 192.168.1.20:37185 123456"));
    }

    @Test
    public void preservesWhitespaceInsideDoubleQuotes() {
        assertEquals(Arrays.asList("shell", "echo hello world"),
                AdbHelper.parseCommandArgs("shell \"echo hello world\""));
    }

    @Test
    public void preservesWhitespaceInsideSingleQuotes() {
        assertEquals(Arrays.asList("push", "file name.txt", "/sdcard/"),
                AdbHelper.parseCommandArgs("push 'file name.txt' /sdcard/"));
    }

    @Test
    public void doesNotTreatDifferentQuoteTypesAsClosingQuotes() {
        assertEquals(Arrays.asList("echo", "it's fine"),
                AdbHelper.parseCommandArgs("echo \"it's fine\""));
    }

    @Test
    public void preservesEmptyQuotedArgument() {
        assertEquals(Arrays.asList("shell", ""),
                AdbHelper.parseCommandArgs("shell \"\""));
    }

    @Test
    public void supportsEscapedSpacesAndQuotes() {
        assertEquals(Arrays.asList("connect", "host name:5555", "say \"hi\""),
                AdbHelper.parseCommandArgs("connect host\\ name:5555 'say \"hi\"'"));
    }

    @Test
    public void returnsEmptyListForEmptyInput() {
        assertEquals(Collections.emptyList(), AdbHelper.parseCommandArgs(""));
    }

    @Test
    public void acceptsNullInput() {
        assertEquals(Collections.emptyList(), AdbHelper.parseCommandArgs(null));
    }
}
