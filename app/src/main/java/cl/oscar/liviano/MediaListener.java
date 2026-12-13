package cl.oscar.liviano;

import android.service.notification.NotificationListenerService;

/**
 * Vacío a propósito. Solo existe para que Android le dé permiso al launcher
 * de leer la música que está sonando (título, artista, carátula).
 * No lee ni guarda notificaciones.
 */
public class MediaListener extends NotificationListenerService {
}
