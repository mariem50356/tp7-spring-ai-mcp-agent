package com.exemple.historique.client;

import com.exemple.calcul.grpc.CalculGrpc;
import com.exemple.calcul.grpc.CalculReponse;
import com.exemple.calcul.grpc.CalculRequest;
import io.grpc.ManagedChannel;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.grpc.client.GrpcChannelFactory;
import org.springframework.stereotype.Service;

/**
 * Client gRPC de calcul-service : trouve les instances dans l'annuaire Eureka, les sollicite
 * a tour de role (round robin) et reutilise un canal HTTP/2 par instance.
 */
@Service
public class CalculGrpcClient {

    private static final String SERVICE = "calcul-service"; // nom dans l'annuaire

    private final DiscoveryClient discoveryClient;   // acces a la copie locale de l'annuaire
    private final GrpcChannelFactory channelFactory; // fabrique de canaux (Spring gRPC)

    // Un canal par adresse "hote:port", cree a la premiere utilisation puis reutilise
    private final Map<String, ManagedChannel> canaux = new ConcurrentHashMap<>();

    // Compteur du tour de role
    private final AtomicInteger compteur = new AtomicInteger();

    public CalculGrpcClient(DiscoveryClient discoveryClient, GrpcChannelFactory channelFactory) {
        this.discoveryClient = discoveryClient;
        this.channelFactory = channelFactory;
    }

    /**
     * Demande le calcul a UNE instance de calcul-service, en gRPC.
     *
     * @throws io.grpc.StatusRuntimeException erreur gRPC (INVALID_ARGUMENT, UNAVAILABLE...)
     * @throws IllegalStateException          aucune instance de calcul-service dans l'annuaire
     */
    public CalculReponse calculer(String operateur, int a, int b) {
        // 1. Les instances connues de l'annuaire (copie locale renouvelee periodiquement)
        List<ServiceInstance> instances = discoveryClient.getInstances(SERVICE);
        if (instances.isEmpty()) {
            throw new IllegalStateException("Aucune instance de " + SERVICE + " dans l'annuaire");
        }

        // 2. Tour de role : instance 0, 1, 0, 1...
        ServiceInstance instance = instances.get(
                Math.floorMod(compteur.getAndIncrement(), instances.size()));

        // 3. Le port gRPC vient des metadonnees publiees par calcul-service (grpc.port)
        String portGrpc = instance.getMetadata().getOrDefault("grpc.port", "9090");
        String adresse = instance.getHost() + ":" + portGrpc;

        // 4. Le canal vers cette instance (cree une seule fois par adresse)
        ManagedChannel canal = canaux.computeIfAbsent(adresse, channelFactory::createChannel);

        // 5. Le stub bloquant : l'appel distant comme une methode locale
        CalculRequest requete = CalculRequest.newBuilder()
                .setOperateur(operateur).setA(a).setB(b).build();
        System.out.println("[historique-service] gRPC -> " + adresse + " : " + operateur);
        return CalculGrpc.newBlockingStub(canal).calculer(requete);
    }
}
