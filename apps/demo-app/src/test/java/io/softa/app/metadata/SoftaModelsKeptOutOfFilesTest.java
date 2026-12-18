package io.softa.app.metadata;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

import io.softa.framework.orm.annotation.Model;
import io.softa.starter.metadata.scanner.ClasspathScannerSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The softa models that keep their rows out of export and import ({@code @Model(enableImportExport = false)}).
 *
 * <p>An export reads an encrypted field decrypted, and unmasked ({@code @DataMask} is on for the API reads, not
 * for a file), and the export endpoints name the model in a parameter, so refusing a model's own endpoints
 * does not reach them. Every softa model that stores something in an encrypted field is held to the switch
 * here, where demo-app's classpath holds them all: a new one fails the build until it sets it.
 *
 * <p>The named ones hold no encrypted field: a password hash, a password link found by its token hash, a
 * database password stored as it is.
 */
class SoftaModelsKeptOutOfFilesTest {

    private static final Set<String> NAMED = Set.of("UserCredential", "UserInvitation", "SysDataSource");

    /** The models that store a credential encrypted today: the scan must find them, or it checked nothing. */
    private static final Set<String> KNOWN_ENCRYPTED = Set.of("MailSendServerConfig", "MailReceiveServerConfig",
            "PlatformMailSendServer", "PlatformMailReceiveServer", "SmsProviderConfig", "AiModel", "DesignAppEnv");

    private static final Map<String, Class<?>> MODELS = new ClasspathScannerSupport(List.of("io.softa"))
            .findModelClasses().stream()
            .collect(Collectors.toMap(Class::getSimpleName, Function.identity()));

    @Test
    void everyModelWithAnEncryptedFieldKeepsOutOfFiles() {
        Set<String> encrypted = MODELS.values().stream()
                .filter(SoftaModelsKeptOutOfFilesTest::hasEncryptedField)
                .map(Class::getSimpleName)
                .collect(Collectors.toSet());
        assertTrue(encrypted.containsAll(KNOWN_ENCRYPTED), "found: " + encrypted);

        List<String> open = encrypted.stream()
                .filter(name -> importExportEnabled(MODELS.get(name)))
                .sorted()
                .toList();
        assertEquals(List.of(), open, "an export would hand out these models' encrypted fields decrypted");
    }

    @Test
    void theNamedModelsKeepOutOfFiles() {
        for (String name : NAMED) {
            Class<?> type = MODELS.get(name);
            assertNotNull(type, name + " is a softa model");
            assertFalse(importExportEnabled(type), name);
        }
    }

    private static boolean importExportEnabled(Class<?> type) {
        return type.getAnnotation(Model.class).enableImportExport();
    }

    /** A field of the class or a superclass declared {@code encrypted = true}. */
    private static boolean hasEncryptedField(Class<?> type) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (java.lang.reflect.Field field : c.getDeclaredFields()) {
                io.softa.framework.orm.annotation.Field annotation =
                        field.getAnnotation(io.softa.framework.orm.annotation.Field.class);
                if (annotation != null && annotation.encrypted()) {
                    return true;
                }
            }
        }
        return false;
    }
}
