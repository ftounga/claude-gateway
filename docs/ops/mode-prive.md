# Mode « appareils approuvés » (F-289) — guide d'activation et d'exploitation

Le mode privé rend le portail **invisible** à tout navigateur sans badge d'appareil : une page `404 Not Found`
anonyme, octet pour octet celle d'un nginx vide, sur le statique (`/`, bundle, favicon, manifest, `/p/…`) comme sur
l'API. Il est **désactivé au déploiement** et réversible à tout moment. Cadrage :
`docs/features/F-289/CADRAGE-F-289-mode-appareils-approuves.md`.

## 1. Ce qui se passe AVANT l'activation (aucune action du PO)

Dès le déploiement, mode toujours désactivé, **chaque navigateur où une session est ouverte reçoit son badge
automatiquement** : au chargement de l'application, après une connexion, et dans la WebView du compagnon Android quand
le pont natif livre sa session (`POST /api/devices/badge`, authentifié par la session).

- Couvre : le PC, Chrome EDENRED, Chrome CAGIP, le téléphone, la PWA installée, le compagnon — **il suffit de les
  ouvrir une fois** (connecté) après le déploiement.
- Le badge est un cookie `__Host-cg_d` (`HttpOnly`, `Secure`, `SameSite=Lax`), un an **glissant** : il est reconduit
  à chaque chargement.
- Pourquoi c'est nécessaire : la session vit dans le `localStorage` et part en en-tête ; la toute première requête
  HTML n'en porte aucune. Sans badge posé d'avance, la page serait refusée avant que l'application ne démarre.
- Visiteur anonyme : **jamais** de badge (pas de session, pas d'appel).
- Un appareil connecté mais encore sans badge (vieille version en cache, par exemple) est **noté** : il apparaît dans
  l'avertissement de l'écran d'activation.

## 2. Activer (PO, rôle ADMIN)

1. Ouvrir le portail sur chaque appareil à garder (connecté). Rien d'autre à faire.
2. **Paramètres › Appareils approuvés** : vérifier la liste (nom, origine, dernière visite).
3. Lire le bloc **Mode privé** :
   - « Aucun appareil vu sans badge ces 14 derniers jours » → prêt ;
   - sinon la liste des appareils **qui seraient coupés** : ouvrir le portail dessus (connecté), puis recharger
     l'écran.
4. **Activer le mode privé** → confirmer. Dans le même geste, cet appareil reçoit son badge (il ne peut pas se couper
   lui-même).
5. Le **code de secours** s'affiche **une seule fois** (format `XXXXX-XXXXX-XXXXX-XXXXX`, avec son lien) : le noter
   hors du portail (gestionnaire de mots de passe). Il n'est stocké que haché.

Désactiver : même écran, **Désactiver le mode privé**. Le code de secours est alors annulé ; une nouvelle activation en
émet un nouveau.

## 3. Ajouter un NOUVEL appareil (mode actif)

Sur un appareil déjà approuvé : **Paramètres › Appareils approuvés › Ajouter un appareil**. Un lien (et son QR code)
valable **10 minutes, une seule fois** s'affiche. L'ouvrir sur le nouvel appareil → « Approuver cet appareil » → il
reçoit son badge et arrive sur le portail. Lien périmé ou déjà utilisé : 404 neutre.

Postes clients (EDENRED, CAGIP) : même procédure, depuis leur Chrome. Les **runners** ne sont pas concernés (exemptés).

## 4. Retirer un appareil

**Retirer** sur la ligne → confirmation → le badge est révoqué **immédiatement**. Mode actif : l'appareil ne voit plus
que la 404 (son service worker se désinscrit à la prochaine vérification, `ngsw.json` lui répondant 404). Mode
désactivé : l'appareil retrouvera un badge à sa prochaine visite connectée — le déconnecter aussi.

## 5. Tous les appareils perdus : le code de secours

Ouvrir `https://<hôte>/api/devices/recover/<CODE>` sur un nouveau navigateur → « Approuver cet appareil ». Le code
reste valable jusqu'à la prochaine activation (il n'est pas consommé) ; après usage, se reconnecter puis désactiver /
réactiver pour en obtenir un nouveau.

## 6. Coupure d'urgence (sans l'écran)

Si plus aucun appareil n'entre et le code est perdu :

```bash
kubectl -n claude-gateway-staging set env deployment/claude-gateway-backend APP_PRIVATE_MODE_FORCE_OFF=true
kubectl -n claude-gateway-staging rollout status deployment/claude-gateway-backend
```

Le mode est alors ignoré (le portail redevient visible) ; l'écran affiche « coupé depuis le cluster » et refuse
l'activation. Se reconnecter, puis retirer la variable (`APP_PRIVATE_MODE_FORCE_OFF-`) pour réactiver. ⚠️ Un rollout
tue les tours d'agent en cours (vérifier `runner_audit` d'abord).

## 7. Ce qui reste exempté (jamais de badge exigé)

Trafic interne au cluster (sondes, `jarvis-voice`, relais), runners (`/api/runner/**`), relais interne
(`/api/internal/**`), webhooks de paiement (`POST /api/webhook/**`), serveur MCP et son OAuth (connecteurs IA),
émission de badge (`/api/devices/enroll/*`, `/api/devices/recover/*`). Une réponse d'erreur sur ces chemins est
elle-même remplacée par la 404 neutre. Inventaire complet et tests : cadrage §9.

## 8. Limites connues

- **Pages partagées `/p/…`** : invisibles pour les destinataires tant que le mode est actif (décision D5).
- **Compagnon appairé APRÈS l'activation** : sa WebView n'a pas de badge et ne peut pas ouvrir de lien d'ajout ;
  désactiver le mode le temps de l'appairage, puis réactiver.
- **Service worker / ancienne version en cache** : un appareil resté sur un bundle d'avant F-289 ne s'est pas
  pré-badgé ; il apparaît dans l'avertissement d'activation — le recharger une fois.
- **Frontend fermé par défaut** : backend injoignable ⇒ tout le statique répond 404 (même mode désactivé).
- Le service vocal (`/voice/**`) répond la 404 neutre, mais son WebSocket s'ouvre avant de réclamer son ticket.

## 9. Vérifier depuis l'extérieur

```bash
curl -si https://<hôte>/ | head -5            # mode actif, sans badge : 404, "Server: nginx", sans version
curl -s  https://<hôte>/robots.txt            # User-agent: * / Disallow: /
curl -si https://<hôte>/api/me | head -1      # 404 (pas 401)
```
