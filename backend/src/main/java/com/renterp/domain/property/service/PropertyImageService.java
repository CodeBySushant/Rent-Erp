package com.renterp.domain.property.service;

import com.renterp.common.exception.ApiException;
import com.renterp.common.exception.ResourceNotFoundException;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.file.entity.StoredFile;
import com.renterp.domain.file.entity.StoredFile.FilePurpose;
import com.renterp.domain.file.repository.StoredFileRepository;
import com.renterp.domain.file.service.FileService;
import com.renterp.domain.property.dto.PropertyResponse;
import com.renterp.domain.property.entity.Property;
import com.renterp.domain.property.repository.PropertyRepository;
import com.renterp.domain.propertyaccess.entity.PropertyAccess.AccessRole;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Batch 33: a property's photo. The app crops it to the property cards' shape
 * and uploads it (purpose PROPERTY_IMAGE: PNG, JPG or WebP, at most 2 MB -
 * checked by {@link FileService}), then sets it here. Owners and managers
 * only. The file must be the caller's own PROPERTY_IMAGE upload; it is tied to
 * the property so everyone with access can see it. A replaced or removed
 * photo is discarded.
 */
@Service
public class PropertyImageService {

    private static final Logger log = LogManager.getLogger(PropertyImageService.class);

    private final PropertyRepository properties;
    private final StoredFileRepository files;
    private final FileService fileService;
    private final AccessGuard guard;

    public PropertyImageService(PropertyRepository properties, StoredFileRepository files,
                                FileService fileService, AccessGuard guard) {
        this.properties = properties;
        this.files = files;
        this.fileService = fileService;
        this.guard = guard;
    }

    @Transactional
    public PropertyResponse set(UUID propertyId, UUID fileId) {
        AuthUser user = guard.requireUser();
        guard.requirePropertyAccess(propertyId, AccessRole.MANAGER);
        Property property = load(propertyId);
        StoredFile f = files.findByIdAndDeletedAtIsNull(fileId).orElseThrow(() -> ApiException.badRequest(
                "FILE_NOT_FOUND", "The photo could not be found. Upload it again."));
        if (f.getPurpose() != FilePurpose.PROPERTY_IMAGE
                || (!user.isAdmin() && !user.userId().equals(f.getOwnerUserId()))) {
            throw ApiException.badRequest("FILE_INVALID", "Upload the photo as a property photo.");
        }
        fileService.attachToProperty(f, propertyId);
        UUID old = property.getImageFileId();
        property.setImageFileId(f.getId());
        properties.save(property);
        if (old != null && !old.equals(f.getId())) {
            fileService.discard(old);
        }
        log.info("Property photo set — property: {}, file: {}", propertyId, f.getId());
        return PropertyResponse.from(property);
    }

    @Transactional
    public PropertyResponse remove(UUID propertyId) {
        guard.requireUser();
        guard.requirePropertyAccess(propertyId, AccessRole.MANAGER);
        Property property = load(propertyId);
        UUID old = property.getImageFileId();
        if (old != null) {
            property.setImageFileId(null);
            properties.save(property);
            fileService.discard(old);
            log.info("Property photo removed — property: {}", propertyId);
        }
        return PropertyResponse.from(property);
    }

    private Property load(UUID id) {
        Property p = properties.findById(id).orElseThrow(() -> new ResourceNotFoundException("Property", "id", id));
        if (!p.isActive()) {
            throw ApiException.conflict("PROPERTY_INACTIVE", "This property has been closed. Changes are no longer possible.");
        }
        return p;
    }
}
