/********************************************************************
 *  As a subpart of Twake Mail, this file is edited by Linagora.    *
 *                                                                  *
 *  https://twake-mail.com/                                         *
 *  https://linagora.com                                            *
 *                                                                  *
 *  This file is subject to The Affero Gnu Public License           *
 *  version 3.                                                      *
 *                                                                  *
 *  https://www.gnu.org/licenses/agpl-3.0.en.html                   *
 *                                                                  *
 *  This program is distributed in the hope that it will be         *
 *  useful, but WITHOUT ANY WARRANTY; without even the implied      *
 *  warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR         *
 *  PURPOSE. See the GNU Affero General Public License for          *
 *  more details.                                                   *
 ********************************************************************/

package com.linagora.calendar.storage.ldap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.Optional;

import org.apache.commons.configuration2.plist.PropertyListConfiguration;
import org.apache.james.core.Domain;
import org.apache.james.core.Username;
import org.apache.james.user.ldap.LdapRepositoryConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.google.common.collect.ImmutableMap;
import com.linagora.calendar.storage.UserContactResolver.UserContact;
import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.sdk.Entry;
import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.LDAPException;

class LdapPhotoHostDAOTest {
    private static final String BASE_DN = "dc=example,dc=com";
    private static final String ACCOUNTS = "ou=accounts," + BASE_DN;
    private static final String MEMBERS = "ou=members," + BASE_DN;
    private static final Username ALICE = Username.of("alice.martin@example.com");
    private static final Username BOB = Username.of("bob.durand@example.com");
    private static final Domain DOMAIN = Domain.of("example.com");
    private static final String ALICE_PICTURE = "https://alice.example.net/public/avatar?fallback=404";

    private InMemoryDirectoryServer ldap;
    private LDAPConnectionPool pool;
    private LdapRepositoryConfiguration ldapConfiguration;

    @BeforeEach
    void setUp() throws Exception {
        InMemoryDirectoryServerConfig serverConfiguration = new InMemoryDirectoryServerConfig(BASE_DN);
        serverConfiguration.setSchema(null);
        ldap = new InMemoryDirectoryServer(serverConfiguration);
        ldap.startListening();
        ldap.add(new Entry("dn: " + BASE_DN, "objectClass: domain", "dc: example"));
        ldap.add(new Entry("dn: " + ACCOUNTS, "objectClass: organizationalUnit", "ou: accounts"));
        ldap.add(new Entry("dn: " + MEMBERS, "objectClass: organizationalUnit", "ou: members"));
        ldap.add(new Entry("dn: ou=org1," + MEMBERS, "objectClass: organizationalUnit", "ou: org1"));
        pool = new LDAPConnectionPool(ldap.getConnection(), 1, 2);

        PropertyListConfiguration properties = new PropertyListConfiguration();
        properties.addProperty("[@ldapHost]", "ldap://127.0.0.1:" + ldap.getListenPort());
        properties.addProperty("[@userBase]", ACCOUNTS);
        properties.addProperty("[@userObjectClass]", "inetOrgPerson");
        properties.addProperty("[@userIdAttribute]", "mail");
        properties.addProperty("[@connectionTimeout]", "2000");
        properties.addProperty("[@readTimeout]", "2000");
        ldapConfiguration = LdapRepositoryConfiguration.from(properties);

        addAccount(ALICE);
        addAccount(BOB);
    }

    @AfterEach
    void tearDown() {
        pool.close();
        ldap.shutDown(true);
    }

    @Test
    void resolveShouldReadThePictureHostOnTheEntryOfTheMember() throws Exception {
        // Given a member whose workspace is on their own entry only, not on their account
        addMember("alice", "alice.example.net", ALICE.asString());

        // When the contact of that member is resolved
        Optional<UserContact> contact = resolve(ALICE, Optional.of(MEMBERS));

        // Then it points to their picture
        assertThat(contact.flatMap(UserContact::photoUrl)).contains(ALICE_PICTURE);
    }

    @Test
    void resolveShouldCarryNoPictureWithoutPhotoBase() throws Exception {
        // Given a member having a workspace, and no photo base
        addMember("alice", "alice.example.net", ALICE.asString());

        // When the contact of that member is resolved
        Optional<UserContact> contact = resolve(ALICE, Optional.empty());

        // Then it is resolved without picture
        assertThat(contact).isPresent();
        assertThat(contact.flatMap(UserContact::photoUrl)).isEmpty();
    }

    @Test
    void resolveShouldCarryNoPictureWhenTheMemberHasNoWorkspace() throws Exception {
        // Given a member without workspace
        ldap.add(new Entry("dn: uid=alice,ou=org1," + MEMBERS, "objectClass: inetOrgPerson", "uid: alice", "mail: " + ALICE.asString()));

        // When the contact of that member is resolved
        Optional<UserContact> contact = resolve(ALICE, Optional.of(MEMBERS));

        // Then it is resolved without picture
        assertThat(contact).isPresent();
        assertThat(contact.flatMap(UserContact::photoUrl)).isEmpty();
    }

    @Test
    void resolveShouldCarryNoPictureWhenSeveralEntriesHaveTheMail() throws Exception {
        // Given two entries with a workspace and the same mail address
        addMember("alice", "alice.example.net", ALICE.asString());
        addMember("alice2", "alice2.example.net", ALICE.asString());

        // When the contact of that member is resolved
        Optional<UserContact> contact = resolve(ALICE, Optional.of(MEMBERS));

        // Then it is resolved without picture
        assertThat(contact).isPresent();
        assertThat(contact.flatMap(UserContact::photoUrl)).isEmpty();
    }

    @Test
    void resolveShouldFailWhenThePhotoBaseDoesNotExist() {
        // Given a photo base the LDAP does not have
        // When the contact of a member is resolved
        // Then it fails, so that no card loses its picture
        assertThatThrownBy(() -> resolve(ALICE, Optional.of("ou=missing," + BASE_DN)))
            .hasCauseInstanceOf(LDAPException.class);
    }

    @Test
    void domainMembersShouldGiveEachMemberTheirPictureHostWithOneMoreSearch() throws Exception {
        // Given Alice, whose entry has upper case letters in its mail, and Bob, whose entry has a second mail address
        addMember("alice", "alice.example.net", "Alice.Martin@example.com");
        addMember("bob", "bob.example.net", "bob@example.com", BOB.asString());
        long searches = searches();

        // When the members of the domain are listed
        Map<String, Optional<String>> hosts = photoHostsOfDomainMembers();

        // Then each has their own host, with one search for the members and one for the hosts
        assertThat(hosts).containsOnly(
            Map.entry(ALICE.asString(), Optional.of("alice.example.net")),
            Map.entry(BOB.asString(), Optional.of("bob.example.net")));
        assertThat(searches() - searches).isEqualTo(2);
    }

    @Test
    void domainMembersShouldGiveNoPictureHostToMailsOfSeveralEntries() throws Exception {
        // Given two entries with the mail address of Alice, and one with that of Bob
        addMember("alice", "alice.example.net", ALICE.asString());
        addMember("alice2", "alice2.example.net", ALICE.asString());
        addMember("bob", "bob.example.net", BOB.asString());

        // When the members of the domain are listed
        Map<String, Optional<String>> hosts = photoHostsOfDomainMembers();

        // Then Alice has none, and Bob keeps theirs
        assertThat(hosts).containsOnly(
            Map.entry(ALICE.asString(), Optional.empty()),
            Map.entry(BOB.asString(), Optional.of("bob.example.net")));
    }

    private Optional<UserContact> resolve(Username username, Optional<String> photoBase) {
        LdapVCardPropertiesConfiguration configuration = configuration(photoBase);
        return new LdapUserContactResolver(new LdapUserDAO(ldapConfiguration, pool, configuration),
            new LdapUserContactMapper(configuration), new LdapPhotoHostDAO(pool, configuration))
            .resolve(username)
            .block();
    }

    private Map<String, Optional<String>> photoHostsOfDomainMembers() {
        LdapVCardPropertiesConfiguration configuration = configuration(Optional.of(MEMBERS));
        return new DefaultLdapDomainMemberProvider(ldapConfiguration, pool, configuration, new LdapPhotoHostDAO(pool, configuration))
            .domainMembers(DOMAIN)
            .collectMap(user -> user.mail().orElseThrow().asString(), LdapUser::photoHost)
            .block();
    }

    private static LdapVCardPropertiesConfiguration configuration(Optional<String> photoBase) {
        return new LdapVCardPropertiesConfiguration(ImmutableMap.of(), "telephoneNumber", photoBase);
    }

    private long searches() {
        return pool.getConnectionPoolStatistics().getNumSuccessfulCheckouts();
    }

    private void addAccount(Username username) throws Exception {
        ldap.add(new Entry("dn: uid=" + username.asString() + "," + ACCOUNTS,
            "objectClass: inetOrgPerson", "uid: " + username.asString(), "cn: " + username.getLocalPart(), "sn: Member", "mail: " + username.asString()));
    }

    private void addMember(String uid, String host, String... mails) throws LDAPException {
        Entry entry = new Entry("uid=" + uid + ",ou=org1," + MEMBERS);
        entry.addAttribute("objectClass", "inetOrgPerson");
        entry.addAttribute("uid", uid);
        entry.addAttribute("mail", mails);
        entry.addAttribute("twakeWorkspaceUrl", host);
        ldap.add(entry);
    }
}
