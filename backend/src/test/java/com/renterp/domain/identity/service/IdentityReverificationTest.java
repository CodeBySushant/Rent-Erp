package com.renterp.domain.identity.service;

import com.renterp.common.exception.ApiException;
import com.renterp.domain.auth.entity.User.UserRole;
import com.renterp.domain.auth.repository.UserRepository;
import com.renterp.domain.auth.security.AccessGuard;
import com.renterp.domain.auth.security.AuthUser;
import com.renterp.domain.file.entity.StoredFile;
import com.renterp.domain.file.entity.StoredFile.FilePurpose;
import com.renterp.domain.file.repository.StoredFileRepository;
import com.renterp.domain.identity.dto.AdminReverificationResponse;
import com.renterp.domain.identity.dto.IdentityResponse;
import com.renterp.domain.identity.dto.SubmitIdentityRequest;
import com.renterp.domain.identity.entity.IdentityReverificationRequest;
import com.renterp.domain.identity.entity.IdentityReverificationRequest.Status;
import com.renterp.domain.identity.entity.OwnerIdentity;
import com.renterp.domain.identity.repository.IdentityReverificationRepository;
import com.renterp.domain.identity.repository.OwnerIdentityRepository;
import com.renterp.domain.tenancy.entity.TenantKyc.IdType;
import com.renterp.domain.tenancy.repository.TenantKycRepository;
import com.renterp.domain.tenancy.repository.TenantProfileRepository;
import com.renterp.domain.tenancy.service.TenantProfileLinker;
import com.renterp.domain.tenancy.service.TenantProfileService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** Batch 33: a verified owner's documents are read-only until a re-verification is approved. */
class IdentityReverificationTest {

    private final UUID me = UUID.randomUUID();
    private final UUID front = UUID.randomUUID();
    private final UUID selfie = UUID.randomUUID();
    private final AccessGuard guard = mock(AccessGuard.class);
    private final OwnerIdentityRepository owners = mock(OwnerIdentityRepository.class);
    private final StoredFileRepository files = mock(StoredFileRepository.class);
    private final IdentityReverificationRepository requests = mock(IdentityReverificationRepository.class);
    private final IdentityService service = new IdentityService(guard, owners, files, mock(UserRepository.class),
            mock(TenantProfileRepository.class), mock(TenantProfileService.class), mock(TenantKycRepository.class),
            mock(TenantProfileLinker.class), requests);
    private OwnerIdentity stored;

    @BeforeEach
    void setUp() {
        when(guard.requireUser()).thenReturn(new AuthUser(me, UUID.randomUUID(), UserRole.LANDLORD));
        stored = OwnerIdentity.builder().userId(me).idType(IdType.CITIZENSHIP).idNumber("12-34-56789")
                .idFrontFileId(UUID.randomUUID()).selfieFileId(UUID.randomUUID()).submittedAt(Instant.now()).build();
        when(owners.findById(me)).thenReturn(Optional.of(stored));
        when(owners.saveAndFlush(any(OwnerIdentity.class))).thenAnswer(i -> i.getArgument(0));
        when(requests.save(any(IdentityReverificationRequest.class))).thenAnswer(i -> i.getArgument(0));
        when(requests.saveAndFlush(any(IdentityReverificationRequest.class))).thenAnswer(i -> i.getArgument(0));
        when(requests.findFirstByUserIdAndSideAndStatusIn(any(), any(), anyCollection())).thenReturn(Optional.empty());
        when(requests.findFirstByUserIdAndSideOrderByRequestedAtDesc(any(), any())).thenReturn(Optional.empty());
        when(files.findByIdAndDeletedAtIsNull(front)).thenReturn(Optional.of(
                StoredFile.builder().ownerUserId(me).purpose(FilePurpose.KYC_ID_FRONT).build()));
        when(files.findByIdAndDeletedAtIsNull(selfie)).thenReturn(Optional.of(
                StoredFile.builder().ownerUserId(me).purpose(FilePurpose.KYC_SELFIE).build()));
    }

    private SubmitIdentityRequest newDocuments() {
        return new SubmitIdentityRequest(IdType.PASSPORT, "PA1234567", front, null, selfie);
    }

    private IdentityReverificationRequest request(Status status) {
        return IdentityReverificationRequest.builder().id(UUID.randomUUID()).userId(me)
                .status(status).requestedAt(Instant.now()).build();
    }

    @Test
    void submittedDetailsAreReadOnly() {
        IdentityResponse r = service.mine("OWNER");
        assertThat(r.submitted()).isTrue();
        assertThat(r.canUpdate()).isFalse();
        assertThat(r.idFrontFileId()).isEqualTo(stored.getIdFrontFileId());
        assertThat(r.reverification()).isNull();
    }

    @Test
    void verifiedDocumentsCannotBeReplacedWithoutARequest() {
        assertThatThrownBy(() -> service.submit(newDocuments(), "OWNER"))
                .isInstanceOf(ApiException.class).hasMessageContaining("Request re-verification");
        verify(owners, never()).saveAndFlush(any());
    }

    @Test
    void aRequestIsPendingAndShown() {
        IdentityReverificationRequest pending = request(Status.PENDING);
        when(requests.findFirstByUserIdAndSideOrderByRequestedAtDesc(eq(me), any())).thenReturn(Optional.of(pending));

        IdentityResponse r = service.requestReverification("New passport", "OWNER");

        ArgumentCaptor<IdentityReverificationRequest> saved = ArgumentCaptor.forClass(IdentityReverificationRequest.class);
        verify(requests).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(Status.PENDING);
        assertThat(saved.getValue().getReason()).isEqualTo("New passport");
        assertThat(r.reverification().status()).isEqualTo("PENDING");
        assertThat(r.canUpdate()).isFalse();
    }

    @Test
    void aSecondRequestIsRefused() {
        when(requests.findFirstByUserIdAndSideAndStatusIn(eq(me), any(), anyCollection()))
                .thenReturn(Optional.of(request(Status.PENDING)));
        assertThatThrownBy(() -> service.requestReverification(null, "OWNER"))
                .isInstanceOf(ApiException.class).hasMessageContaining("already requested");
        verify(requests, never()).saveAndFlush(any());
    }

    @Test
    void nothingSubmittedMeansNothingToReverify() {
        when(owners.findById(me)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.requestReverification(null, "OWNER")).isInstanceOf(ApiException.class);
    }

    @Test
    void pendingStillBlocksNewDocuments() {
        when(requests.findFirstByUserIdAndSideAndStatusIn(eq(me), any(), anyCollection()))
                .thenReturn(Optional.of(request(Status.PENDING)));
        assertThatThrownBy(() -> service.submit(newDocuments(), "OWNER"))
                .isInstanceOf(ApiException.class).hasMessageContaining("waiting for review");
    }

    @Test
    void approvedLetsTheOwnerUploadNewDocumentsOnce() {
        IdentityReverificationRequest approved = request(Status.APPROVED);
        when(requests.findFirstByUserIdAndSideAndStatusIn(eq(me), any(), anyCollection()))
                .thenReturn(Optional.of(approved));
        when(requests.findFirstByUserIdAndSideOrderByRequestedAtDesc(eq(me), any())).thenReturn(Optional.of(approved));
        assertThat(service.mine("OWNER").canUpdate()).isTrue();
        UUID oldFront = stored.getIdFrontFileId();

        IdentityResponse r = service.submit(newDocuments(), "OWNER");

        assertThat(stored.getIdType()).isEqualTo(IdType.PASSPORT);
        assertThat(stored.getIdFrontFileId()).isEqualTo(front);
        assertThat(approved.getStatus()).isEqualTo(Status.COMPLETED);
        assertThat(approved.getCompletedAt()).isNotNull();
        assertThat(approved.getPreviousIdFrontFileId()).isEqualTo(oldFront);
        assertThat(approved.getPreviousIdType()).isEqualTo("CITIZENSHIP");
        assertThat(r.canUpdate()).isFalse();
        assertThat(r.reverification().status()).isEqualTo("COMPLETED");
    }

    @Test
    void onlyAnAdminDecides() {
        doThrow(ApiException.forbidden("Only an administrator can do this.")).when(guard).requireAdmin();
        assertThatThrownBy(() -> service.decideReverification(UUID.randomUUID(), true, null))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void anAdminApprovesOrRejectsWithANote() {
        IdentityReverificationRequest pending = request(Status.PENDING);
        when(requests.findById(pending.getId())).thenReturn(Optional.of(pending));

        assertThatThrownBy(() -> service.decideReverification(pending.getId(), false, " "))
                .isInstanceOf(ApiException.class).hasMessageContaining("why");
        AdminReverificationResponse ok = service.decideReverification(pending.getId(), true, null);

        assertThat(ok.status()).isEqualTo("APPROVED");
        assertThat(pending.getDecidedBy()).isEqualTo(me);
        assertThatThrownBy(() -> service.decideReverification(pending.getId(), true, null))
                .isInstanceOf(ApiException.class).hasMessageContaining("already");
    }
}
