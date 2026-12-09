package net.es.nsi.pce.path.api;

import com.google.common.collect.Ordering;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.GenericEntity;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.xml.bind.JAXBElement;
import net.es.nsi.pce.jaxb.path.FindPathAlgorithmType;
import net.es.nsi.pce.jaxb.path.FindPathRequestType;
import net.es.nsi.pce.jaxb.path.FindPathResponseType;
import net.es.nsi.pce.jaxb.path.FindPathStatusType;
import net.es.nsi.pce.jaxb.path.ObjectFactory;
import net.es.nsi.pce.jaxb.path.OrderedStpType;
import net.es.nsi.pce.jaxb.path.P2PServiceBaseType;
import net.es.nsi.pce.jaxb.path.ReplyToType;
import net.es.nsi.pce.jaxb.path.ResolvedPathType;
import net.es.nsi.pce.jaxb.path.StpListType;
import net.es.nsi.pce.jaxb.path.TraceType;
import net.es.nsi.pce.jersey.RestClient;
import net.es.nsi.pce.jersey.RestServer;
import net.es.nsi.pce.jersey.Utilities;
import net.es.nsi.pce.path.services.Point2Point;
import net.es.nsi.pce.path.services.Service;
import net.es.nsi.pce.pf.Algorithms;
import net.es.nsi.pce.pf.PathfinderCore;
import net.es.nsi.pce.pf.api.NsiError;
import net.es.nsi.pce.pf.api.PCEConstraints;
import net.es.nsi.pce.pf.api.PathSegment;
import net.es.nsi.pce.pf.api.cons.Constraint;
import net.es.nsi.pce.schema.PathApiParser;
import net.es.nsi.pce.schema.XmlUtilities;
import net.es.nsi.pce.spring.SpringApplicationContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeansException;

/**
 * Find Path REST service will perform path computation on provided NSI service
 * request.  Results to path computation are returned to the client using an
 * HTTP POST operation to the provided client endpoint.
 *
 * @author hacksaw
 */
@Path("/paths")
public class FindPathService {
    private final Logger log = LoggerFactory.getLogger(getClass());

    // Factory for FindPath request and response messages.
    private final static ObjectFactory factory = new ObjectFactory();

    @GET
    @Produces({ MediaType.APPLICATION_JSON, MediaType.APPLICATION_XML, "application/vnd.net.es.pce.v1+json", "application/vnd.net.es.pce.v1+xml" })
    public Response ping() throws Exception {
        log.debug("ping: PING!");
        return Response.ok().build();
    }

    /**
     * JAX-RS annotated method exposing the FindPath operation.  This method
     * supports both JSON and XML encodings.
     *
     * The following status codes will be returned:
     *  - ACCEPTED (202) if the request has been accepted for processing.
     *  - BAD REQUEST (400) if the request is malformed.
     *  - SERVER ERROR (500) if there is an unexpected exception.
     *
     * @param accept The MediaType the client will accept in a response.  Used if MediaType is not specified in the replyTo field.
     * @param request The client find path request.
     * @return HTTP Response object identifying a status of the request.
     * @throws java.lang.Exception
     *
     */
    @POST
    @Path("/find")
    @Produces({ MediaType.APPLICATION_JSON, MediaType.APPLICATION_XML, "application/vnd.net.es.pce.v1+json", "application/vnd.net.es.pce.v1+xml" })
    @Consumes({ MediaType.APPLICATION_JSON, MediaType.APPLICATION_XML, "application/vnd.net.es.pce.v1+json", "application/vnd.net.es.pce.v1+xml" })
    public Response findPath(@HeaderParam("Accept") String accept, FindPathRequestType request) throws Exception {
        // Verify we have a request body.
        if (request == null) {
            log.error("findPath: empty request received.");
            return RestServer.getBadRequestError("request is empty");
        }

        // Log the incoming request.
        if (log.isDebugEnabled()) {
            log.debug("*** findPath: \n" + XmlUtilities.jaxbToString(FindPathRequestType.class, request));
        }

        // We need a correlationId to send back a response.
        String correlationId = request.getCorrelationId();
        if (correlationId == null || correlationId.isEmpty()) {
            log.error("findPath: invalid correlationId element received.");
            return RestServer.getBadRequestError("correlationId");
        }

        // ReplyTo is needed to send back a path response.
        ReplyToType replyTo = request.getReplyTo();
        if (replyTo == null ||
                replyTo.getUrl() == null || replyTo.getUrl().isEmpty()) {
            log.error("findPath: invalid replyTo element received.");
            return RestServer.getBadRequestError("replyTo");
        }

        String mediaType = replyTo.getMediaType();
        if (mediaType == null || mediaType.isEmpty()) {
            // If MediaType is not provided then use client ACCEPT field.
            mediaType = accept;
            replyTo.setMediaType(accept);
        }
        if (!Utilities.validMediaType(mediaType)) {
            log.error("findPath: Unsupported mediaType element received.");
            return RestServer.getBadRequestError("mediaType");
        }

        // We need to have a valid algorithm to start processing.
        FindPathAlgorithmType algorithm = request.getAlgorithm();
        if (algorithm == null) {
            algorithm = FindPathAlgorithmType.TREE;
        }
        else if (!Algorithms.contains(algorithm)) {
            log.error("findPath: Unsupported algorithm element received.");
            return RestServer.getBadRequestError("algorithm");
        }

        // Deterine if the specified serviceType is supported.
        String serviceType = request.getServiceType();
        List<Service> services = Service.getServiceByType(serviceType);
        if (services.isEmpty()) {
            log.error("findPath: Unsupported serviceType element received.");
            return RestServer.getBadRequestError("serviceType");
        }

        log.info("findPath: correlationId={}, algorithm={}, serviceType={}, replyTo={}",
                correlationId, algorithm, serviceType, replyTo.getUrl());

        // TODO: Place the Path Finding and FindPathResponse building code
        // in a separate model and route via Scala.

        // Build the Path finding response.
        FindPathResponseType resp = new FindPathResponseType();
        resp.setCorrelationId(request.getCorrelationId());
        resp.setStatus(FindPathStatusType.SUCCESS);

        // Invoke the path finder on associated service elements.
        PathfinderCore pathfinderCore;
        try {
            pathfinderCore = (PathfinderCore) SpringApplicationContext.getBean("pathfinderCore");
        }
        catch (BeansException be) {
            log.error("findPath: Cannot find pathfinderCore bean.", be);
            return RestServer.getInternalServerError("pathfinderCore");
        }

        // Inspect each element stored as an ANY to see if it is associated
        // with our serviceType.  At the moment we are invoking these in
        // sequence and not sending all elements pf the serviceType into the
        // PCE at the same time.
        for (Object obj : request.getAny()) {
           if (obj instanceof jakarta.xml.bind.JAXBElement) {
                JAXBElement<?> jaxb = (JAXBElement<?>) obj;

                // We need to pull out those service elements associated with
                // the specified serviceType.
                Service inService = Service.getService(jaxb.getName().toString());

                // Is this service element in the list of service elements
                // associated with the serviceType?
                if (services.contains(inService)) {
                    // Invoke the service specific path finder.
                    if (inService.equals(Service.P2PS) && jaxb.getValue() instanceof P2PServiceBaseType) {
                        P2PServiceBaseType p2ps = P2PServiceBaseType.class.cast(jaxb.getValue());
                        Point2Point p2p = new Point2Point();

                        // Convert the findPath API to constraints.
                        Set<Constraint> contraints = new HashSet<>();
                        contraints.addAll(PCEConstraints.getConstraints(request.getStartTime(), request.getEndTime(), serviceType, request.getConstraints()));

                        // Now the service specific constraints.
                        // -- We stopped modelling individual P2P constraints due to
                        //    complexity of ERO.  Instead we now add the P2PServiceBaseType
                        //    directly as a constraint.
                        //Set<Constraint> addConstraints = p2p.addConstraints(p2ps);
                        //contraints.addAll(addConstraints);

                        // Add the P2PServiceBaseType object as a constraint.
                        Constraint p2pContstraint = p2p.addConstraint(p2ps);
                        contraints.add(p2pContstraint);

                        log.info("findPath: correlationId={}, sourceSTP={}, destSTP={}, ero={}", correlationId,
                                p2ps.getSourceSTP(), p2ps.getDestSTP(), eroToString(p2ps.getEro()));

                        try {
                            long start = System.currentTimeMillis();
                            net.es.nsi.pce.pf.api.Path path = pathfinderCore.findPath(algorithm, contraints, convertTrace(request.getTrace()), request.getNsaId());
                            log.info("findPath: correlationId={}, found {} segment(s) in {} ms", correlationId,
                                    path.getPathSegments().size(), System.currentTimeMillis() - start);
                            for (PathSegment segment : path.getPathSegments()) {
                                log.info("findPath: correlationId={}, segment {} -> {} via {}", correlationId,
                                        segment.getA(), segment.getZ(), segment.getNsaId());
                            }
                            List<ResolvedPathType> resolved = p2p.resolvePath(path);
                            resp.getPath().addAll(resolved);
                        }
                        catch (WebApplicationException app) {
                            log.error("findPath: findPath P2PS failed", app);
                            if (Exceptions.getFindPathErrorType(app).isPresent()) {
                                resp.setStatus(FindPathStatusType.FAILED);
                                resp.setFindPathError(Exceptions.getFindPathErrorType(app).get());
                            }
                            else {
                                throw app;
                            }
                        }
                        catch (Exception ex) {
                            log.error("findPath: findPath P2PS failed", ex);
                            resp.setStatus(FindPathStatusType.FAILED);
                            resp.setFindPathError(NsiError.getFindPathError(ex.getMessage()));
                            break;
                        }
                    }
                    else {
                        log.error("Service element parsing error: " + inService.getQname());
                    }
                }
                else {
                    log.error("Found element " + jaxb.getName().toString() + " that is not part of service definition " + request.getServiceType());
                    return RestServer.getBadRequestError(jaxb.getName().toString() + " not in " + request.getServiceType());
                }
            }
        }

        // Now sent a response back for fun.
        JAXBElement<FindPathResponseType> jaxbRequest = factory.createFindPathResponse(resp);

        Client client = RestClient.getInstance().get();

        Response response;
        WebTarget webTarget = client.target(replyTo.getUrl());
        try {
            response = webTarget.request(mediaType).post(Entity.entity(new GenericEntity<JAXBElement<FindPathResponseType>>(jaxbRequest) {}, mediaType));

            log.info("findPath: correlationId={}, sent {} to {}, HTTP {}", correlationId,
                    resp.getStatus().name(), replyTo.getUrl(), response.getStatus());
            if (log.isDebugEnabled()) {
                String element = PathApiParser.getInstance().jaxbToString(jaxbRequest);
                log.debug(element);
            }
        }
        catch (WebApplicationException wex) {
            log.error("Send of path results failed", wex);
            return RestServer.getBadRequestError("Send of path results to endpoint " + replyTo.getUrl() + "failed with status " + wex.getResponse().getStatus());
        }
        catch (Exception ex) {
            log.error("Send of path results failed", ex);
            return RestServer.getBadRequestError("Send of path results to endpoint " + replyTo.getUrl() + "failed with " + ex.getLocalizedMessage());
        }

        response.close();
        return Response.accepted().build();
    }

    private static String eroToString(StpListType ero) {
        if (ero == null) {
            return "[]";
        }
        return ero.getOrderedSTP().stream()
                .sorted(Comparator.comparingInt(OrderedStpType::getOrder))
                .map(OrderedStpType::getStp)
                .collect(Collectors.joining(", ", "[", "]"));
    }

    public List<String> convertTrace(List<TraceType> trace) {
        Comparator<TraceType> traceComp = new Comparator<TraceType>() {
            @Override
            public int compare(TraceType b1, TraceType b2) {
                if (b1.getIndex() < b2.getIndex()) {
                    return -1;
                }
                else if (b1.getIndex() == b2.getIndex()) {
                    return 0;
                }
                else {
                    return 1;
                }
            }
        };

        List<TraceType> sortedList = Ordering.from(traceComp).sortedCopy(trace);

        List<String> list = new ArrayList<>();
        for (TraceType item : sortedList) {
            list.add(item.getValue());
        }
        return list;
    }
}