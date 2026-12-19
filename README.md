# TP7 — Agent IA avec Spring AI, MCP et Gemini

> Dépôt de configuration compagnon : https://github.com/mariem50356/tp7-config-repo

**Matière** : Architecture MicroServices — MPSRCC1, Faculté des Sciences de Sfax, 2026-2027
**Réalisé par** : Mariem Amri

## Exécution

**Prérequis** : JDK 17+ (21 recommandé), Maven 3.9+ (intégré à IntelliJ IDEA), Git.

> **Deux dépôts** : le dossier `calculatrice-config-repo/` est un **dépôt Git séparé** (livré à côté de ce projet). Initialisez-le
> (`git init -b main && git add . && git commit -m "feat: configuration initiale"`) avant de lancer `config-service`.

Variables d'environnement : `CONFIG_REPO_URI` (`config-service`) et `GOOGLE_API_KEY` (`assistant-service`, clé Google AI Studio — **secret, jamais dans Git** : `./scripts/check-secrets.sh` avant chaque push).

```bash
mvn clean package -DskipTests
java -jar eureka-service/target/eureka-service-0.0.1-SNAPSHOT.jar
java -jar config-service/target/config-service-0.0.1-SNAPSHOT.jar
java -jar calcul-service/target/calcul-service-0.0.1-SNAPSHOT.jar
java -jar calcul-service/target/calcul-service-0.0.1-SNAPSHOT.jar --server.port=8083 --spring.grpc.server.port=9093
java -jar historique-service/target/historique-service-0.0.1-SNAPSHOT.jar
java -jar assistant-service/target/assistant-service-0.0.1-SNAPSHOT.jar                   # 8090
java -jar gateway-service/target/gateway-service-0.0.1-SNAPSHOT.jar
```

Test : `GET http://localhost:8090/outils` (7 outils) puis `GET http://localhost:8090/chat?question=Combien font 8 plus 2 ?`.

## 1. Objectif

Ajouter à l'architecture un **agent conversationnel** (`assistant-service`, port 8090) : l'utilisateur écrit en français, un LLM comprend la demande et appelle les microservices comme des **outils**
grâce au **Model Context Protocol (MCP)**. Le LLM ne calcule jamais lui-même : il demande à `calcul-service` ou à `historique-service` d'exécuter l'opération.

> **Choix du LLM** : le sujet prévoit Groq. L'inscription à la console Groq a échoué (page d'authentification en erreur, accès refusé depuis le réseau) ; le projet utilise donc
> **Google Gemini** à la place, avec le starter `spring-ai-starter-model-google-genai`. Seuls la dépendance du module `assistant-service` et les propriétés du modèle changent.

| Microservice | MCP | Outils |
|---|---|---|
| `calcul-service` | serveur (`calcul-mcp-server`) | `somme`, `soustraction`, `produit`, `division` |
| `historique-service` | serveur (`historique-mcp-server`) | `enregistrerOperation`, `listerOperations`, `lireOperation` |
| `assistant-service` | client des deux serveurs | découvre les 7 outils au démarrage |

## 2. Réalisation

### 2.1 Serveurs MCP

Dépendance `spring-ai-starter-mcp-server-webmvc` (BOM `spring-ai-bom`) ; les méthodes Java deviennent des outils avec `@McpTool` et `@McpToolParam` (`CalculTools`, `HistoriqueTools`).
Le LLM ne voit que le **nom**, la **description** et les **paramètres** de chaque outil : ces descriptions sont essentielles. La division par zéro est transformée en exception au message en clair, que le LLM explique à l'utilisateur.
`enregistrerOperation` appelle `calcul-service` en gRPC (client du TP6) avant d'enregistrer le résultat : c'est `historique-service` qui garantit que le résultat enregistré est juste.

Configuration dans le dépôt de configuration :

```properties
spring.ai.mcp.server.name=calcul-mcp-server
spring.ai.mcp.server.protocol=STATELESS      # chaque POST /mcp est indépendant : répartissable entre instances
spring.ai.mcp.server.type=SYNC
spring.ai.mcp.server.annotation-scanner.enabled=true
```

### 2.2 `assistant-service`

- `CalculatriceAgent` : un `ChatClient` configuré avec un **prompt système** (réponses en français, outils obligatoires pour tout calcul, `JE NE SAIS PAS` hors sujet),
  la **mémoire de conversation** (`MessageChatMemoryAdvisor`, identifiant de conversation) et les outils MCP (`defaultToolCallbacks`).
- `AssistantController` : `GET /chat?question=...&conversation=...` et `GET /outils` (noms des outils découverts).
- Le client MCP se connecte aux deux serveurs (`spring.ai.mcp.client.streamable-http.connections.*`).
- Modèle : `spring.ai.model.chat=google-genai`, `spring.ai.google.genai.chat.model=gemini-3.5-flash-lite`, température 0.2.
- **Clé d'API** : lue dans la variable d'environnement `GOOGLE_API_KEY` (`spring.ai.google.genai.api-key=${GOOGLE_API_KEY}` dans le fichier **local**) ; elle n'est jamais dans le dépôt de configuration ni dans Git.

Cheminement de la demande « Enregistre dans l'historique le calcul 137 multiplié par 19 » : Swagger UI → `assistant-service` → HTTPS vers Gemini (prompt, mémoire, définition des 7 outils) → Gemini demande l'appel
de `enregistrerOperation` → `tools/call` MCP vers `historique-service` → `DiscoveryClient` (port `grpc.port`) → gRPC vers `calcul-service` → résultat enregistré → réponse MCP → second envoi à Gemini → réponse en français.

## 3. Tests

| Test | Résultat |
|---|---|
| `GET /outils` | 7 outils : `somme`, `soustraction`, `produit`, `division`, `enregistrerOperation`, `lireOperation`, `listerOperations` |
| `/chat` « Combien font 8 plus 2 ? » | « 8 plus 2 font 10. », code `200` |
| `/chat` « Combien font 25 multiplié par 4 ? » | « 25 multiplié par 4 font 100. », code `200` |
| `/chat` « Calcule 137 multiplié par 19 en utilisant obligatoirement l'outil MCP de calcul. » | « 2603 » ; trace `[calcul-service:8081] MCP produit 137*19` |
| `/chat` « Enregistre dans l'historique le calcul 137 multiplié par 19. » | trace `[historique-service] MCP enregistrerOperation produit 137 19` |
| `/chat` « Liste les opérations enregistrées » | « n°1 : produit de 137 et 19 = 2603.0 » |

![Chat avec l'assistant](captures/17-assistant-chat.png)
![Outil MCP produit dans calcul-service](captures/18-mcp-calcul-produit.png)
![Outil MCP enregistrerOperation dans historique-service](captures/19-mcp-historique-enregistrer.png)
![Swagger de la passerelle, définition assistant-service](captures/16-passerelle-swagger-assistant.png)

> Dans cette capture, le champ *Servers* de la définition `assistant-service` affiche l'adresse directe `http://192.168.56.1:8090` et non celle de la passerelle : un *Execute* depuis cette page
> n'emprunterait donc pas la passerelle (point à vérifier : les en-têtes `X-Forwarded-*`).

> 📝 **Captures à ajouter** : `GET /outils` (7 outils), Eureka avec `ASSISTANT-SERVICE`, la question de refus (`JE NE SAIS PAS`), la question utilisant la mémoire de conversation,
> et les traces DEBUG de l'échange avec le LLM (partie E).

## 4. Difficultés rencontrées

| Problème | Cause | Solution |
|---|---|---|
| Inscription Groq impossible | Authentification en erreur, accès refusé depuis le réseau | Passage à Gemini (starter `google-genai`, variable `GOOGLE_API_KEY`) |
| `404` sur le modèle `gemini-2.5-flash` | Modèle non disponible pour le compte | Modèle `gemini-3.5-flash-lite` dans `assistant-service.properties` (commit, redémarrage) |
| `400` sur `POST /operations` | Jackson 3 refuse `null` pour l'`int id` absent du JSON | `spring.jackson.deserialization.fail-on-null-for-primitives=false` |
| Erreurs `400` de renouvellement de bail Eureka | Instances de calcul mal enregistrées | Redémarrage dans l'ordre prévu : Eureka, Config, calcul (×2), historique, assistant, passerelle |
| `404` sur `/actuator/gateway/routes` | Endpoints Actuator de la passerelle non exposés | `management.endpoints.web.exposure.include: gateway,health` |

## 5. Réponses aux questions

**A.4.1 Description vide ou trompeuse.** Le LLM ne peut choisir l'outil que d'après sa description : s'il est vide ou faux (« additionne deux nombres » pour `division`), il choisit le mauvais outil, ne l'appelle pas, ou fournit de mauvais arguments.

**A.4.2 Interdire au LLM de calculer.** Fiabilité : un LLM peut se tromper ou « halluciner » sur un calcul alors qu'un microservice est déterministe. Rôle des microservices : les règles (limite des opérandes, erreurs) et la traçabilité
sont dans `calcul-service` ; si le LLM calculait lui-même, il contournerait ces contrôles.

**A.4.3 Clients existants.** Non affectés : MCP ajoute seulement un point d'entrée (`/mcp`) ; REST et gRPC restent inchangés. Avantage des microservices : on ajoute un protocole sans toucher aux clients.

**A.4.4 Enregistrement.** C'est `historique-service` (outil `enregistrerOperation`) qui appelle `calcul-service` avec `CalculGrpcClient` (TP6 : `DiscoveryClient`, métadonnée `grpc.port`). Sans LLM, l'agent n'interprète plus
le langage naturel : il reste un `ChatClient` sans modèle ; les microservices et leurs outils MCP continuent de fonctionner.

**A.4.5 Propriétés du dépôt.** Ont leur place dans le dépôt : nom du serveur MCP, URL des serveurs MCP, nom du modèle, adresse de l'API, température. La **clé d'API** ne doit jamais y figurer : c'est un secret, et le dépôt est lisible par quiconque atteint le serveur de configuration.

**B.1** `CalculController`, `CalculGrpcService` et `CalculTools` délèguent à `Calculatrice` ; ils diffèrent par le protocole (HTTP, gRPC, MCP/JSON-RPC) et par le consommateur (client HTTP, microservice, LLM).
Les `@McpTool` ne sont pas sur le contrôleur : celui-ci est lié à HTTP (`ResponseEntity`, `@RequestParam`), alors qu'un outil MCP a besoin d'une description et d'un retour lisible par le LLM.

**B.2** Un message en clair est lu par le LLM, qui l'explique à l'utilisateur ; retourner `-1` ou `0` passerait pour un résultat valide et fausserait la réponse.

**B.3** La limite est vérifiée à trois endroits (contrôleur, service gRPC, outils MCP). Pour ne l'écrire qu'une fois : une classe `@ConfigurationProperties` partagée (ou une méthode de vérification dans un service commun).

**C.1** Les lignes communes entre `OperationController` et `HistoriqueTools` (vérifier l'opérateur, appeler le calcul, ajouter) peuvent être déplacées dans `OperationService`.

**C.2** Si l'agent appelait `calcul-service` puis enregistrait le résultat, c'est le LLM qui devrait garantir que le résultat enregistré est le bon. En passant par `enregistrerOperation`, c'est `historique-service` qui calcule puis enregistre.

**D.1** Chaîne d'une demande d'enregistrement : Swagger → passerelle → `assistant-service` → HTTPS vers le LLM → `tools/call` MCP → `historique-service` → Eureka (lecture de `grpc.port`) → gRPC → `calcul-service` (trace) → résultat → enregistrement → LLM → réponse.
Les allers-retours vers le LLM : un par appel d'outil, plus un pour la réponse finale.

**D.2** Avec l'URL MCP directe (`http://localhost:8081`), toutes les traces `MCP somme` apparaissent dans la console de l'instance 8081 ; avec l'URL de la passerelle (modèle `STATELESS`), elles alternent entre 8081 et 8083. Les traces gRPC alternent toujours
(`CalculGrpcClient` choisit à tour de rôle d'après l'annuaire). Cause : l'URL MCP vient de `assistant-service.properties` (fixe), tandis que `CalculGrpcClient` consulte Eureka.
> 📝 À compléter avec vos six traces.

**D.3** Avec une autre conversation, l'agent n'a pas la mémoire de la question précédente : il ne sait pas à quel « résultat » on se réfère. La mémoire est en RAM, donc perdue au redémarrage ; un `ChatMemoryRepository` JDBC la rendrait persistante.

**D.4** Sans la phrase du prompt, le LLM peut répondre à un calcul simple sans appeler l'outil : la trace dans `calcul-service` peut ne plus apparaître.
> 📝 À compléter avec votre observation.

**E.1** La question 2 a provoqué deux requêtes HTTP vers le LLM (appel d'outil, puis réponse finale) ; la question « Bonjour… » une seule. La seconde requête de la question 2 contient en plus la demande d'appel d'outil du LLM et le résultat de l'outil.

**F.1** Une URL MCP directe correspond à la route à URI fixe du TP4 ; l'URL de la passerelle (`http://localhost:8888/calcul-service`) correspond aux routes `lb://`. C'est la passerelle (Spring Cloud Gateway et LoadBalancer) qui joue, pour MCP,
le rôle de LoadBalancer pour OpenFeign (TP4) et de `CalculGrpcClient` pour gRPC (TP6).

**F.2** En mode `STREAMABLE`, des **sessions collantes** (*sticky sessions*, affinité de session) dans la passerelle garderaient les sessions avec deux instances ; inconvénient : la session est perdue si l'instance tombe, et la répartition devient inégale.

**F.3** Un refresh ne change que ce qui est relu après la création d'un objet (`@RefreshScope`, `@ConfigurationProperties`, niveaux de journalisation). Les objets créés une fois au démarrage (serveurs MCP, URL des clients MCP, protocole `STATELESS`) demandent un redémarrage.

**Synthèse**

1. *Tableau A.3* : serveurs MCP (B, C), agent (D), traces du dialogue (E), passerelle et `STATELESS` (F).
2. *Trajet de `GET :8888/assistant-service/chat?question=Enregistre la somme de 1 et 2`* : client → passerelle → `assistant-service` → HTTPS vers le LLM → `tools/call` MCP → `historique-service` → Eureka (`grpc.port`) →
   gRPC → `calcul-service` → enregistrement → réponse MCP → HTTPS vers le LLM → texte → client.
3. *Quatre façons d'accéder au calcul* : REST direct (client Swagger ou passerelle, contrat = annotations, adresse = passerelle) ; REST + OpenFeign (client = `historique-service`, contrat = interface Feign, adresse = nom Eureka, remplacé au TP6) ;
   gRPC (client = `historique-service`, contrat = `calcul.proto`, adresse = annuaire + `grpc.port`) ; MCP (client = `assistant-service`, contrat = description des outils, adresse = URL de la configuration).
4. *`assistant-service` microservice comme les autres* : mêmes dépendances Spring Cloud (Eureka, config, actuator, springdoc), inscription et route de la passerelle ; il se distingue par le client LLM et le client MCP. Deux instances sont possibles
   derrière la passerelle, mais la mémoire en RAM ne serait pas partagée : il faudrait un `ChatMemoryRepository` JDBC.
5. *Leviers* : prompt trop vague → le LLM calcule lui-même ; description d'outil trompeuse → mauvais outil choisi ; température élevée → appels d'outil moins fiables et réponses variables.
6. *Erreurs* : impossibles : un résultat de calcul faux ou un enregistrement inexact (faits par les microservices). Possibles : mauvaise interprétation de la question, mauvais choix d'outil ou d'arguments, réponse mal rédigée.
7. *Protocoles* : l'agent appelle les deux microservices par MCP ; `historique-service` appelle `calcul-service` en gRPC ; l'agent n'a besoin ni d'OpenFeign ni de gRPC. Une question d'enregistrement traverse HTTP (Swagger), HTTPS (LLM), MCP et gRPC.
8. *Clé d'API* : si elle était dans `application.properties` poussé sur GitHub, n'importe qui pourrait l'utiliser (consommation de quota, usage frauduleux) et la clé resterait dans l'historique Git même supprimée. En production : valeurs chiffrées `{cipher}` ou Vault.
   Elle n'est pas dans `calculatrice-config-repo` car ce dépôt est lisible par quiconque atteint le serveur de configuration.
9. *Autres canaux* (API REST, web, Telegram…) : ils appellent la même classe `CalculatriceAgent` ; l'agent, les serveurs MCP et les microservices ne changent pas.
10. *Sans IntelliJ* : `mvn clean package` à la racine ; définir `CONFIG_REPO_URI` et `GOOGLE_API_KEY` ; puis `java -jar` dans l'ordre `eureka-service`, `config-service`, `calcul-service` (8081 puis 8083 avec `--server.port=8083 --spring.grpc.server.port=9093`), `historique-service`, `assistant-service`, `gateway-service`.
11. *Propriétés ajoutées au dépôt* : `spring.ai.mcp.server.*` (calcul et historique) → redémarrage ; `spring.ai.model.chat`, modèle, température et URL MCP (`assistant-service.properties`) → redémarrage ; niveau de journalisation → simple refresh ; clé d'API → jamais dans le dépôt.
