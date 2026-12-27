package com.mail4all.app;
import org.junit.Test;
import static org.junit.Assert.*;
public class MailTest {
    @Test public void findsVerificationCode() { assertEquals("812405", Mail.otp("Your code: 812405.")); }
    @Test public void ignoresNumbersInsideIdentifiers() { assertEquals("", Mail.otp("idABC123456ZX")); }
    @Test public void ignoresLongNumbers() { assertEquals("", Mail.otp("Tracking 12345678901")); }
    @Test public void noCodeReturnsEmpty() { assertEquals("", Mail.otp("Welcome to your inbox")); }
}
