package net.es.nsi.pce.topology.provider;

import com.google.common.collect.Sets;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.WebTarget;
import jakarta.ws.rs.core.GenericType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.Response.Status;
import jakarta.xml.bind.JAXBException;
import javax.xml.datatype.DatatypeConstants;
import net.es.nsi.pce.jaxb.dds.DocumentListType;
import net.es.nsi.pce.jaxb.dds.DocumentType;
import net.es.nsi.pce.jersey.RestClient;
import net.es.nsi.pce.management.logs.PceErrors;
import net.es.nsi.pce.management.logs.PceLogger;
import net.es.nsi.pce.schema.NsiConstants;
import net.es.nsi.pce.util.UrlHelper;
import net.es.nsi.pce.util.DateUtils;
import org.glassfish.jersey.client.ChunkedInput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class DdsDocumentReader implements DocumentReader {
    private final Logger log = LoggerFactory.getLogger(getClass());
    private final PceLogger topologyLogger = PceLogger.getLogger();

    // The remote location of the file to read.
    private String target;

    // The type of document to read.
    private String type;

    // Time we last read the master topology.
    private long lastModified = 0;

    // A list of full documents matching the specified type.
    private final Map<String, DdsWrapper> ddsDocuments = new ConcurrentHashMap<>();

    // Documents of the specified type discovered as local to this DDS service.
    private DocumentListType localDocuments = new DocumentListType();

    private final RestClient restClient;

    /**
     * Class constructor takes the remote location URL from which to load the
     * NSA's associated NML topology.
     *
     * @param target Location of the NSA's XML based NML topology.
     * @param type
     */
    public DdsDocumentReader(String target, String type) {
        this(target, type, RestClient.getInstance());
    }

    DdsDocumentReader(String target, String type, RestClient restClient) {
        this.target = target;
        this.type = type;
        this.restClient = restClient;
    }

    public DdsDocumentReader() {
        this.restClient = RestClient.getInstance();
    }

    @Override
    public void setTarget(String target) {
        this.target = target;
    }

    @Override
    public void setType(String type) {
        this.type = type;
    }

    /**
     * Get the date the remote topology endpoint reported as the last time the
     * topology document was modified.
     *
     * @return the lastModified date of the remote topology document.
     */
    @Override
    public long getLastModified() {
        return lastModified;
    }

    /**
     * Set the last modified date of the cached remote topology document.
     *
     * @param lastModified the lastModified to set
     */
    @Override
    public void setLastModified(long lastModified) {
        this.lastModified = lastModified;
    }

    private boolean read() throws NotFoundException, JAXBException, UnsupportedEncodingException {
        // The local documents can change, such as when the DDS is given an nsaId, without
        // the document list changing.
        DocumentListType currentLocalDocuments = readLocal();
        boolean isChanged = !sameDocuments(localDocuments, currentLocalDocuments);

        DocumentListType documents = readSummary();
        localDocuments = currentLocalDocuments;

        // If we did not get back any documents then clear previous results.
        if (documents == null || documents.getDocument() == null || documents.getDocument().isEmpty()) {
            if (!ddsDocuments.isEmpty()) {
                isChanged = true;
            }

            ddsDocuments.clear();
            return isChanged;
        }

        // Determine if we have seen this document before, or if it is a newer
        // version than what we currently have.
        HashSet<String> delete = Sets.newHashSet(ddsDocuments.keySet());

        for (DocumentType discovered : documents.getDocument()) {

            DdsWrapper current = ddsDocuments.get(discovered.getId());
            long currentTime = System.currentTimeMillis();

            // Have we seen a version of this document before?
            if (current == null) {
                log.info("read: new document {}, version {}", discovered.getId(), discovered.getVersion());

                // This is a new entry so we need to retrieve the full entry.
                DocumentType entry;
                try {
                    entry = readDetails(discovered.getHref());
                }
                catch (NotFoundException | JAXBException | UnsupportedEncodingException ex) {
                    log.error("read: error reading new resource details for " + discovered.getHref(), ex);
                    continue;
                }

                // If we got the full document store it!
                if (entry != null) {
                    DdsWrapper wrapper = new DdsWrapper();
                    wrapper.setDocument(entry);
                    wrapper.setDiscovered(currentTime - currentTime % 1000);
                    ddsDocuments.put(entry.getId(), wrapper);
                    isChanged = true;
                }
                else {
                    log.debug("read: entry is null for " + discovered.getId());
                }
            }
            else if (current.getDocument().getVersion().compare(discovered.getVersion()) == DatatypeConstants.LESSER) {
                log.info("read: updated document {}, version {}", discovered.getId(), discovered.getVersion());

                // This is a newer version so replace the current one.
                DocumentType entry;
                try {
                    entry = readDetails(discovered.getHref());
                }
                catch (NotFoundException | JAXBException | UnsupportedEncodingException ex) {
                    log.error("read: error reading updated resource details for " + discovered.getHref(), ex);

                    // TODO: Verify we should not delete the old entry on
                    // failure to read new entry.
                    continue;
                }

                if (entry != null) {
                    DdsWrapper wrapper = new DdsWrapper();
                    wrapper.setDocument(entry);
                    wrapper.setDiscovered(currentTime - currentTime % 1000);
                    ddsDocuments.put(entry.getId(), wrapper);
                    delete.remove(current.getDocument().getId());
                    isChanged = true;
                }
            }
            else {
                // We have the same or older verison, but the document is still valid.
                delete.remove(current.getDocument().getId());
            }
        }

        // Delete any old documents no longer in the DDS.
        if (!delete.isEmpty()) {
            isChanged = true;
            for (String id : delete) {
                log.info("read: removed document {}", id);
                ddsDocuments.remove(id);
            }
        }

        log.info("read: {} {} documents, changed={}", ddsDocuments.size(), type, isChanged);

        return isChanged;
    }

    // A local document that changes in content changes its version, and with it the summary.
    private static boolean sameDocuments(DocumentListType a, DocumentListType b) {
        return documentIds(a).equals(documentIds(b));
    }

    private static Set<String> documentIds(DocumentListType documents) {
        return documents.getDocument().stream().map(DocumentType::getId).collect(Collectors.toSet());
    }

    private DocumentListType readSummary() throws NotFoundException, JAXBException, UnsupportedEncodingException {
        // Use the REST client to retrieve the master topology as a string.
        Client client = restClient.get();
        final WebTarget webGet = client.target(target).path("documents");

        Response response = null;
        try {
            log.debug("readSummary: reading document type=" + type);
            String encode = URLEncoder.encode(type, "UTF-8");
            response = webGet.queryParam("type", encode).queryParam("summary", true).request(NsiConstants.NSI_DDS_V1_XML).get();
        }
        catch (Exception ex) {
            topologyLogger.errorAudit(PceErrors.AUDIT_DDS_COMMS, target, ex.getMessage());

            if (response != null) {
                response.close();
            }
            //client.close();
            throw ex;
        }

        if (response.getStatus() != Status.OK.getStatusCode()) {
            topologyLogger.errorAudit(PceErrors.AUDIT_DDS_COMMS, target, Integer.toString(response.getStatus()));
            response.close();
            //client.close();
            throw new NotFoundException("Failed to retrieve document summary (" + response.getStatus() + ") from target=" + target);
        }

        // We want to store the last modified date as viewed from the HTTP server.
        Date lastMod = response.getLastModified();
        if (lastMod != null) {
            log.debug("read: Updating last modified time " + DateUtils.formatDate(lastMod, DateUtils.PATTERN_RFC1123));
            setLastModified(lastMod.getTime());
        }

        DocumentListType documents = null;
        try (final ChunkedInput<DocumentListType> chunkedInput = response.readEntity(new GenericType<ChunkedInput<DocumentListType>>() {})) {
            DocumentListType chunk;
            while ((chunk = chunkedInput.read()) != null) {
                documents = chunk;
            }
        }

        response.close();
        //client.close();
        return documents;
    }

    private DocumentType readDetails(String href) throws NotFoundException, JAXBException, UnsupportedEncodingException {
        // Determine of the provided URL is a fully qualified (absolute) URI,
        // or if it is relative and required appending of host information.
        Client client = restClient.get();
        final WebTarget webGet;
        if (UrlHelper.isAbsolute(href)) {
            log.debug("readDetails: absolute URI " + href);
            webGet = client.target(href);
        }
        else {
            log.debug("readDetails: relative URI " + href);
            webGet = client.target(target).path(href);
        }

        Response response = null;
        try {
            log.debug("readDetails: reading URL " + webGet.getUri().toASCIIString());
            response = webGet.request(NsiConstants.NSI_DDS_V1_XML).get();
        }
        catch (Exception ex) {
            topologyLogger.errorAudit(PceErrors.AUDIT_DDS_COMMS, webGet.getUri().toASCIIString(), ex.getMessage());

            if (response != null) {
                response.close();
            }
            //client.close();
            throw ex;
        }

        if (response.getStatus() != Status.OK.getStatusCode()) {
            topologyLogger.errorAudit(PceErrors.AUDIT_DDS_COMMS, webGet.getUri().toASCIIString(), Integer.toString(response.getStatus()));
            response.close();
            //client.close();
            throw new NotFoundException("Failed to retrieve document (" + response.getStatus() + ") from target=" + webGet.getUri().toASCIIString());
        }

        // We want to store the last modified date as viewed from the HTTP server.
        Date lastMod = response.getLastModified();
        if (lastMod != null) {
            log.debug("read: Updating last modified time " + DateUtils.formatDate(lastMod, DateUtils.PATTERN_RFC1123));
            setLastModified(lastMod.getTime());
        }

        DocumentType document = null;
        try (final ChunkedInput<DocumentType> chunkedInput = response.readEntity(new GenericType<ChunkedInput<DocumentType>>() {})) {
            DocumentType chunk;
            while ((chunk = chunkedInput.read()) != null) {
                document = chunk;
            }
        }

        response.close();
        //client.close();
        return document;
    }

    private DocumentListType readLocal() throws NotFoundException, JAXBException, UnsupportedEncodingException {
         // Use the REST client to retrieve the document.
        Client client = restClient.get();

        String encode = URLEncoder.encode(type, "UTF-8");
        final WebTarget webGet = client.target(target).path("local").path(encode);

        Response response = null;
        try {
            log.debug("readLocal: target URL " + webGet.getUri().toASCIIString());
            response = webGet.request(NsiConstants.NSI_DDS_V1_XML).get();
        }
        catch (Exception ex) {
            topologyLogger.errorAudit(PceErrors.AUDIT_DDS_COMMS, webGet.getUri().toASCIIString(), ex.getMessage());
            if (response != null) {
                response.close();
            }
            //client.close();
            throw ex;
        }

        // A DDS without a configured local NSA, such as nsi-dds without nsaId,
        // answers bad request: it has no local documents.
        if (response.getStatus() == Status.BAD_REQUEST.getStatusCode()) {
            log.debug("readLocal: DDS has no local documents (HTTP {}) at {}", response.getStatus(), webGet.getUri().toASCIIString());
            response.close();
            return new DocumentListType();
        }

        if (response.getStatus() != Status.OK.getStatusCode()) {
            topologyLogger.errorAudit(PceErrors.AUDIT_DDS_COMMS, webGet.getUri().toASCIIString(), Integer.toString(response.getStatus()));
            response.close();
            //client.close();
            throw new NotFoundException("Failed to retrieve document (" + response.getStatus() + ") from target=" + webGet.getUri().toASCIIString() + ", path=local/" + encode);
        }

        DocumentListType documents = null;
        try (final ChunkedInput<DocumentListType> chunkedInput = response.readEntity(new GenericType<ChunkedInput<DocumentListType>>() {})) {
            DocumentListType chunk;
            while ((chunk = chunkedInput.read()) != null) {
                documents = chunk;
            }
        }

        response.close();
        //client.close();
        return documents != null ? documents : new DocumentListType();
    }

    @Override
    public Map<String, DdsWrapper> get() throws NotFoundException, JAXBException, UnsupportedEncodingException {
        read();
        return Collections.unmodifiableMap(ddsDocuments);
    }

    @Override
    public Map<String, DdsWrapper> getIfModified() throws NotFoundException, JAXBException, UnsupportedEncodingException {
        if (read() == true) {
            return Collections.unmodifiableMap(ddsDocuments);
        }

        return null;
    }

    /**
     * @return the localDocuments
     */
    @Override
    public DocumentListType getLocalDocuments() {
        return localDocuments;
    }
}
