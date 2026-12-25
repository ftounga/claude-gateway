package fr.claudegateway.agent;

/**
 * Le fournisseur refuse une <b>image</b> de la requête (F-310 / SF-310-01) : dimensions, poids ou contenu.
 *
 * <p>Exception <b>neutre</b>, cousine d'{@link AgentMalformedRequestException} mais distincte : la séquence de
 * messages est valide, la réassainir puis la relancer redonnerait le même refus. La boucle relance une fois
 * <b>sans les images</b>, puis rend un message clair.</p>
 */
public class AgentImageRejectedException extends RuntimeException {

    public AgentImageRejectedException(String message, Throwable cause) {
        super(message, cause);
    }

    public AgentImageRejectedException(String message) {
        super(message);
    }
}
