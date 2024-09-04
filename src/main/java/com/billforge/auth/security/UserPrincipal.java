package com.billforge.auth.security;

import lombok.Getter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;

@Getter
public class UserPrincipal implements UserDetails {

    private final Long id;
    private final String email;
    private final String password;
    private final Long tenantId;
    private final String schemaName;
    private final Long roleId;
    private final String role;
    private final Collection<? extends GrantedAuthority> authorities;
    private final boolean mustChangePassword;

    public UserPrincipal(Long id, String email, String password, Long tenantId,
                         String schemaName, Long roleId, String role, List<String> permissions) {
        this(id, email, password, tenantId, schemaName, roleId, role, permissions, false);
    }

    public UserPrincipal(Long id, String email, String password, Long tenantId,
                         String schemaName, Long roleId, String role, List<String> permissions,
                         boolean mustChangePassword) {
        this.id = id;
        this.email = email;
        this.password = password;
        this.tenantId = tenantId;
        this.schemaName = schemaName;
        this.roleId = roleId;
        this.role = role;
        this.authorities = permissions.stream()
                .map(SimpleGrantedAuthority::new)
                .collect(Collectors.toList());
        this.mustChangePassword = mustChangePassword;
    }

    @Override
    public String getUsername() {
        return email;
    }

    @Override
    public boolean isAccountNonExpired() {
        return true;
    }

    @Override
    public boolean isAccountNonLocked() {
        return true;
    }

    @Override
    public boolean isCredentialsNonExpired() {
        return true;
    }

    @Override
    public boolean isEnabled() {
        return true;
    }
}
