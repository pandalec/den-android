// ISshAuthenticationService.aidl
package org.openintents.ssh.authentication;

import android.content.Intent;

interface ISshAuthenticationService {
    Intent execute(in Intent intent);
}
