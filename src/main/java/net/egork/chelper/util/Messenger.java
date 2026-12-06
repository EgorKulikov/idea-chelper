package net.egork.chelper.util;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;

/**
 * @author egorku@yandex-team.ru
 */
public class Messenger {
    /**
     * Notifications are shown as HTML: text that comes from outside (task names from the browser, paths,
     * messages of tools) goes through this first.
     */
    public static String escape(String text) {
        return text == null ? "" : com.intellij.openapi.util.text.StringUtil.escapeXmlEntities(text);
    }

    public static void publishMessage(String message, NotificationType type) {
        Notifications.Bus.notify(new Notification("chelper", "CHelper", message, type));
    }
}
