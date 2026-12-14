package com.thanh.backend.auth.entity;

import com.thanh.backend.auth.enums.UserRole;
import com.thanh.backend.common.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class User extends BaseEntity {

    @Column(unique = true, nullable = false)
    private String email;

    private String demoAlias;

    // SpringPhysicalNamingStrategy tự convert passwordHash → password_hash
    @Column(nullable = false)
    private String passwordHash;

    @Column(nullable = false)
    private String fullName;

    @Column(unique = true, nullable = false, length = 20)
    private String phone;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private UserRole role;

    /**
     * A detached copy for request-scoped use, built from cached, immutable state. The password hash is left out on
     * purpose: nothing on the authenticated-request path reads it, and it should not sit in a cache.
     */
    public static User detached(Long id, java.time.OffsetDateTime createdAt, java.time.OffsetDateTime updatedAt,
                                String email, String demoAlias, String fullName, String phone, UserRole role) {
        User user = User.builder().email(email).demoAlias(demoAlias).fullName(fullName).phone(phone).role(role).build();
        user.restoreIdentity(id, createdAt, updatedAt);
        return user;
    }
}
