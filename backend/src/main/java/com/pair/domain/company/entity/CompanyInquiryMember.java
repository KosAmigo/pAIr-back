package com.pair.domain.company.entity;

import com.pair.global.security.CurrentUser;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "company_inquiry_members")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CompanyInquiryMember {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "inquiry_member_id")
    private Long id;

    @Column(name = "inquiry_id", nullable = false)
    private Long inquiryId;

    @Column(nullable = false, length = 50)
    private String name;

    @Column(nullable = false)
    private String email;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private CurrentUser.Role role;

    public CompanyInquiryMember(Long inquiryId, String name, String email, CurrentUser.Role role) {
        this.inquiryId = inquiryId;
        this.name = name;
        this.email = email;
        this.role = role;
    }

}
