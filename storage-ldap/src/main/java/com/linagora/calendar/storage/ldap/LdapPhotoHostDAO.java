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

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import jakarta.inject.Inject;

import org.apache.james.core.Domain;
import org.apache.james.core.Username;

import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableSetMultimap;
import com.unboundid.ldap.sdk.Filter;
import com.unboundid.ldap.sdk.LDAPConnectionPool;
import com.unboundid.ldap.sdk.LDAPSearchException;
import com.unboundid.ldap.sdk.SearchResultEntry;
import com.unboundid.ldap.sdk.SearchScope;

/**
 * Reads the hosts serving the pictures of the members on their own entries, under {@code ldap.vcard.photo.base}: the
 * user base may hold accounts created for them, which do not carry it.
 */
public class LdapPhotoHostDAO {
    private static final String HOST_ATTRIBUTE = "twakeWorkspaceUrl";
    private static final String MAIL_ATTRIBUTE = "mail";
    private static final String NO_PREFIX = null;
    private static final String[] NO_MIDDLE = new String[0];

    private final LDAPConnectionPool ldapConnectionPool;
    private final Optional<String> photoBase;

    @Inject
    public LdapPhotoHostDAO(LDAPConnectionPool ldapConnectionPool, LdapVCardPropertiesConfiguration vcardPropertiesConfiguration) {
        this.ldapConnectionPool = ldapConnectionPool;
        this.photoBase = vcardPropertiesConfiguration.photoBase();
    }

    public Optional<String> findByMail(Username username) throws LDAPSearchException {
        return Optional.ofNullable(hostsByMail(Filter.createEqualityFilter(MAIL_ATTRIBUTE, username.asString()))
            .get(normalize(username.asString())));
    }

    /**
     * Hosts of the members of the domain, keyed by their lower cased mail addresses.
     */
    public ImmutableMap<String, String> findByDomain(Domain domain) throws LDAPSearchException {
        return hostsByMail(Filter.createSubstringFilter(MAIL_ATTRIBUTE, NO_PREFIX, NO_MIDDLE, "@" + domain.name()));
    }

    static String normalize(String mail) {
        return mail.toLowerCase(Locale.US);
    }

    private ImmutableMap<String, String> hostsByMail(Filter mailFilter) throws LDAPSearchException {
        if (photoBase.isEmpty()) {
            return ImmutableMap.of();
        }
        Filter filter = Filter.createANDFilter(mailFilter, Filter.createPresenceFilter(HOST_ATTRIBUTE));
        ImmutableSetMultimap<String, SearchResultEntry> entriesByMail = ldapConnectionPool
            .search(photoBase.get(), SearchScope.SUB, filter, MAIL_ATTRIBUTE, HOST_ATTRIBUTE)
            .getSearchEntries()
            .stream()
            .flatMap(entry -> Stream.of(entry.getAttributeValues(MAIL_ATTRIBUTE))
                .map(mail -> Map.entry(normalize(mail), entry)))
            .collect(ImmutableSetMultimap.toImmutableSetMultimap(Map.Entry::getKey, Map.Entry::getValue));

        // Nothing tells which of several entries is the member: showing no picture is better than the one of someone else.
        return entriesByMail.asMap().entrySet().stream()
            .filter(entries -> entries.getValue().size() == 1)
            .collect(ImmutableMap.toImmutableMap(Map.Entry::getKey,
                entries -> entries.getValue().iterator().next().getAttributeValue(HOST_ATTRIBUTE)));
    }
}
