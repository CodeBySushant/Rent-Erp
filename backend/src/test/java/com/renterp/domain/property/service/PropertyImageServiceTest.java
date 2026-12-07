package com.renterp.domain.property.service;

import com.renterp.common.exception.ApiException;
import com.renterp.domain.auth.entity.User.UserRole;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Batch 33: a property's photo is the owner's own PROPERTY_IMAGE upload. */
class PropertyImageServiceTest {

    private final PropertyRepository properties = mock(PropertyRepository.class);
    private final StoredFileRepository files = mock(StoredFileRepository.class);
    private final FileService fileService = mock(FileService.class);
    private final AccessGuard guard = mock(AccessGuard.class);
    private final PropertyImageService service = new PropertyImageService(properties, files, fileService, guard);

    private final UUID me = UUID.randomUUID();
    private Property property;

    @BeforeEach
    void setUp() {
        when(guard.requireUser()).thenReturn(new AuthUser(me, UUID.randomUUID(), UserRole.LANDLORD));
        property = Property.builder().name("Test House").joinCode("TH-KTM-1234").ownerUserId(me).build();
        property.setId(UUID.randomUUID());
        when(properties.findById(property.getId())).thenReturn(Optional.of(property));
        when(properties.save(any(Property.class))).thenAnswer(i -> i.getArgument(0));
    }

    private StoredFile upload(UUID owner, FilePurpose purpose) {
        StoredFile f = StoredFile.builder().id(UUID.randomUUID()).ownerUserId(owner).purpose(purpose).build();
        when(files.findByIdAndDeletedAtIsNull(f.getId())).thenReturn(Optional.of(f));
        return f;
    }

    @Test
    void theOwnersPhotoBecomesThePropertyPhoto() {
        StoredFile f = upload(me, FilePurpose.PROPERTY_IMAGE);

        PropertyResponse r = service.set(property.getId(), f.getId());

        verify(guard).requirePropertyAccess(property.getId(), AccessRole.MANAGER);
        verify(fileService).attachToProperty(f, property.getId());
        assertThat(property.getImageFileId()).isEqualTo(f.getId());
        assertThat(r.getImageUrl()).isEqualTo("/api/v1/files/" + f.getId() + "/content");
    }

    @Test
    void aReplacedPhotoIsDiscarded() {
        UUID old = UUID.randomUUID();
        property.setImageFileId(old);
        StoredFile f = upload(me, FilePurpose.PROPERTY_IMAGE);

        service.set(property.getId(), f.getId());

        verify(fileService).discard(old);
    }

    @Test
    void anotherPurposeOrSomeoneElsesFileIsRefused() {
        StoredFile wrongPurpose = upload(me, FilePurpose.PROFILE_PHOTO);
        StoredFile notMine = upload(UUID.randomUUID(), FilePurpose.PROPERTY_IMAGE);

        assertThatThrownBy(() -> service.set(property.getId(), wrongPurpose.getId())).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.set(property.getId(), notMine.getId())).isInstanceOf(ApiException.class);
        assertThat(property.getImageFileId()).isNull();
    }

    @Test
    void removingFallsBackToTheStockPicture() {
        UUID old = UUID.randomUUID();
        property.setImageFileId(old);

        PropertyResponse r = service.remove(property.getId());

        assertThat(property.getImageFileId()).isNull();
        assertThat(r.getImageUrl()).isNull();
        verify(fileService).discard(old);
    }

    @Test
    void aClosedPropertyCannotChange() {
        property.setActive(false);
        StoredFile f = upload(me, FilePurpose.PROPERTY_IMAGE);
        assertThatThrownBy(() -> service.set(property.getId(), f.getId())).isInstanceOf(ApiException.class);
    }

    @Test
    void aPropertyPhotoIsAtMostTwoMegabytes() {
        assertThat(FilePurpose.PROPERTY_IMAGE.maxBytes()).isEqualTo(2L * 1024 * 1024);
        assertThat(FilePurpose.PROPERTY_IMAGE.imagesOnly()).isTrue();
        assertThat(FilePurpose.PAYMENT_PROOF.maxBytes()).isZero();
    }
}
