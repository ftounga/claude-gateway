package fr.claudegateway.dictation;

import java.util.UUID;

/**
 * F-288 / SF-288-02 — compter une dictée de repli venue de {@code /jarvis} au budget de Jarvis (F-244 / SF-244-01, D3).
 * Implémenté par le module Jarvis ({@code JarvisUsageService}) ; absent, la dictée n'est pas comptée (comme avant
 * sans Jarvis).
 */
public interface DictationClipUsage {

    void addDictationClip(UUID userId, int bytes, String contentType);
}
