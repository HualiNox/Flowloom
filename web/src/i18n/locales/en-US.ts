/**
 * Flowloom Web 英文文案资源表。
 */

import type {LocaleMessages} from '@/i18n/locales/zh-CN';

/** 递归放宽字面量字符串为 string，用于校验多语言结构一致性。 */
type DeepString<T> = {
  readonly [K in keyof T]: T[K] extends string ? string : DeepString<T[K]>;
};

export const EN_US_MESSAGES: DeepString<LocaleMessages> = {
  brand: {
    tagline: 'Personal Multi-Device Programmable Control Plane',
  },
  controls: {
    switchToDark: 'Switch to dark polarity',
    switchToLight: 'Switch to light polarity',
    switchLanguage: '切换至简体中文',
  },
  login: {
    title: 'Sign in',
    subtitle:
      'Authenticate with your administrator credentials for Flowloom Core',
    usernameLabel: 'Administrator Username',
    usernamePlaceholder: 'Enter administrator username',
    passwordLabel: 'Password',
    passwordPlaceholder: 'Enter administrator password',
    showPassword: 'Show password',
    hidePassword: 'Hide password',
    submit: 'Continue',
    submitting: 'Verifying credentials...',
    usernameRequired: 'Please enter the administrator username.',
    passwordRequired: 'Please enter your password.',
    invalidCredentials: 'Invalid username or password.',
    networkError:
      'Unable to reach Flowloom Core. Verify that the backend service is running.',
    unknownError: 'Sign-in failed. Please try again.',
  },
  setupHint: {
    trigger: 'First-time launch?',
    summary:
      'On first startup, Flowloom Core creates the administrator account and writes a generated password to disk:',
    usernameLabel: 'Default username:',
    passwordPathLabel: 'Password file:',
    passwordPathValue: 'secrets/initialAdminPassword',
    note: 'Once initial setup is confirmed, this file is removed automatically.',
  },
  session: {
    authenticatedBadge: 'Core Connected',
    instanceIdLabel: 'Instance ID',
    instanceUrlLabel: 'Instance URL',
    phaseLabel: 'Phase',
    refresh: 'Refresh',
    logout: 'Sign out',
    loggingOut: 'Signing out...',
  },
  dashboard: {
    openNav: 'Open navigation',
    closeNav: 'Close navigation',
    navSectionLabel: 'Workspace Navigation',
    soonTag: 'Soon',
    nav: {
      overview: 'Overview',
      devices: 'Devices',
      workflows: 'Workflows',
      skills: 'Skills',
      settings: 'Settings',
    },
    overview: {
      title: 'Dashboard Overview',
      subtitle: 'Personal multi-device programmable control plane',
      refreshError:
        'Failed to refresh instance status. Verify that the service is running.',
    },
    empty: {
      title: 'Workspace is empty',
      description:
        'This canvas is reserved for upcoming device nodes, programmable workflows, and skill engine panels. No widgets are mounted yet.',
      modules: {
        devices: 'Multi-device orchestration',
        workflows: 'Programmable workflows',
        skills: 'Skills & execution engine',
      },
    },
    instanceCard: {
      title: 'Active Instance Session',
    },
  },
  devices: {
    title: 'Devices',
    subtitle:
      'Manage paired terminal agents or issue one-time registration tokens for new devices',
    refreshAction: 'Refresh',
    addAction: 'Add Device',
    creating: 'Generating...',
    networkError:
      'Unable to reach Flowloom Core. Verify that the backend service is running.',
    createError:
      'Failed to generate a registration token. Check the instance URL configuration and try again.',
    statusError: 'Failed to check registration token status. Please try again.',
    errors: {
      INVALID_REGISTRATION_TOKEN:
        'Registration token is invalid, missing, or already invalidated. Please generate a new one.',
      INSTANCE_NOT_INITIALIZED:
        'Instance is not initialized yet. Complete bootstrap setup first.',
      INVALID_AGENT_ID: 'Invalid device identifier format.',
      AGENT_NOT_FOUND:
        'Target device was not found or has already been removed.',
    },
    list: {
      title: 'Registered Devices',
      subtitle: 'Terminal agents paired via Ed25519 identity handshake',
      countLabel: '{count} total',
      loading: 'Loading registered devices...',
      loadError: 'Failed to load registered devices. Please try again.',
      deleteError: 'Failed to remove device. Please try again.',
      retry: 'Retry',
      createdAtLabel: 'Registered',
      unknownTime: 'Unknown',
      copyId: 'Copy ID',
      copied: 'Copied',
      viewDetail: 'Details',
      deleteAction: 'Remove',
      confirmDelete: 'Confirm',
      cancelDelete: 'Cancel',
    },
    empty: {
      title: 'No registered devices yet',
      description:
        'Generate a one-time registration token and instance URL, then run the registration command on your target terminal to complete the key handshake.',
      cta: 'Generate Registration Token',
    },
    registration: {
      title: 'Device Registration Token',
      subtitle:
        'Run the command below on your target device (default TTL is 15 minutes). Status updates automatically.',
      pollingHint: 'Polling every 3s',
      refreshStatus: 'Check Status',
      regenerate: 'Regenerate',
      dismiss: 'Dismiss',
      commandLabel: 'Terminal Command',
      copyCommand: 'Copy Command',
      copied: 'Copied',
      urlLabel: 'Instance URL',
      copyUrl: 'Copy URL',
      tokenLabel: 'One-Time Token',
      copyToken: 'Copy Token',
      status: {
        PENDING: 'Waiting for device',
        USED: 'Used',
        EXPIRED: 'Expired',
      },
      usedTitle: 'Registration token consumed',
      usedDescription:
        'A device has completed registration with this token; the one-time token has been consumed and removed.',
      expiredTitle: 'Registration token expired',
      expiredDescription:
        'This one-time token has expired. Generate a new token to pair a device.',
      protocolTitle: 'Handshake Sequence',
      protocolSteps: {
        create:
          'Core issues a 32-byte random token and stores only its SHA-256 digest.',
        handshake:
          'Running flowloom register triggers flowloomd to generate an Ed25519 identity and ephemeral X25519 keys for an encrypted challenge.',
        confirm:
          'The agent signs the plaintext challenge and raw request body with its Ed25519 private key; upon verification, the token is consumed and you are redirected to the device detail page.',
      },
    },
  },
  deviceDetail: {
    title: 'Device Details',
    subtitle:
      'This device completed the Ed25519 handshake and is paired with your Flowloom Core instance',
    backToDevices: 'Back to Devices',
    refresh: 'Refresh',
    loading: 'Loading device details...',
    loadError: 'Failed to load device details. Please try again.',
    notFoundTitle: 'Device not found',
    notFoundDescription:
      'No registered agent record matches this identifier in Flowloom Core. It may have been removed or the identifier is invalid.',
    deleteError: 'Failed to remove device. Please try again.',
    registeredBadge: 'Registered',
    identityCardTitle: 'Device Identity',
    agentIdLabel: 'Agent ID (Ed25519 Public Key)',
    createdAtLabel: 'Registered At',
    unknownTime: 'Unknown',
    copyAgentId: 'Copy ID',
    copied: 'Copied',
    deleteAction: 'Remove Device',
    confirmDelete: 'Confirm Remove',
    cancelDelete: 'Cancel',
    empty: {
      title: 'Device detail workspace is empty',
      description:
        'The device identity has been registered. Live telemetry, remote terminal control, and task orchestration modules will be mounted here.',
      modules: {
        telemetry: 'Status & heartbeat telemetry',
        terminal: 'Secure remote control',
        tasks: 'Tasks & workflow execution',
      },
    },
  },
  bootstrap: {
    instanceIdLabel: 'Instance ID',
    networkError:
      'Unable to reach Flowloom Core. Verify that the backend service is running.',
    flow: {
      title: 'Instance Setup',
      subtitle: 'Complete the steps below to initialize your instance',
      upgradeTitle: 'Update Instance Setup',
      upgradeSubtitle: 'Finish configuring the items below to continue',
      completedStatus: 'Configured',
    },
    database: {
      title: 'Configure Database',
      subtitle: 'Enter your database connection details',
      loadingCatalog: 'Loading supported databases...',
      loadError: 'Failed to load supported databases. Please try again.',
      retryLoad: 'Retry',
      testError: 'Database connection test failed. Please try again.',
      saveError: 'Failed to save database configuration. Please try again.',
      typeLabel: 'Database Type',
      hostLabel: 'Host',
      hostPlaceholder: 'e.g. 127.0.0.1 or db.internal',
      hostRequired: 'Please enter the database host.',
      hostInvalid:
        'Host must not contain whitespace or special delimiters (/ ? & # \\\\\\\\ @).',
      portLabel: 'Port',
      portInvalid: 'Port must be an integer between 1 and 65535.',
      databaseLabel: 'Database Name',
      databasePlaceholder: 'e.g. flowloom',
      databaseRequired: 'Please enter the database name.',
      databaseInvalid:
        'Database name must be 1–63 characters of letters, digits, _, ., or -.',
      schemaLabel: 'Schema',
      schemaInvalid:
        'Schema must start with a letter or _ and contain up to 63 characters of letters, digits, _, $, or -.',
      createIfMissingLabel: 'Create database if missing',
      usernameLabel: 'Database Username',
      usernamePlaceholder: 'Enter database username',
      usernameRequired: 'Please enter the database username.',
      passwordLabel: 'Database Password',
      passwordPlaceholder: 'Enter database password',
      passwordRequired: 'Please enter the database password.',
      showPassword: 'Show password',
      hidePassword: 'Hide password',
      sslModeLabel: 'SSL/TLS Mode',
      sslModes: {
        DISABLE: 'DISABLE (No SSL)',
        PREFER: 'PREFER (Prefer SSL)',
        REQUIRE: 'REQUIRE (Require SSL)',
        VERIFY_CA: 'VERIFY_CA (Verify CA)',
        VERIFY_FULL: 'VERIFY_FULL (Verify CA & host)',
      },
      testAction: 'Test Connection',
      testing: 'Testing...',
      submit: 'Save Configuration',
      updateSubmit: 'Update Configuration',
      saving: 'Saving...',
      test: {
        passedTitle: 'Database connection test passed',
        passedSummary:
          'Connectivity, permissions, and migration checks passed.',
        failedTitle: 'Database connection test failed',
      },
    },
    instance: {
      title: 'Configure Instance URL',
      subtitle: 'Set the public base URL for this instance',
      urlLabel: 'Instance URL',
      urlPlaceholder: 'e.g. https://flowloom.example.com',
      urlRequired: 'Please enter the instance URL.',
      urlInvalid: 'Please enter a valid instance URL.',
      urlInvalidScheme: 'Only http and https schemes are supported.',
      urlNoCredentials: 'URL must not contain embedded credentials.',
      urlNoQueryOrFragment:
        'URL must not contain query parameters or fragments.',
      urlNoApiSuffix: 'Enter the base URL without the /api path suffix.',
      testAction: 'Test Connection',
      testing: 'Testing...',
      testError: 'Instance URL reachability test failed. Please try again.',
      saveError: 'Failed to save instance URL. Please try again.',
      submit: 'Save Configuration',
      updateSubmit: 'Update Configuration',
      saving: 'Saving...',
      test: {
        passedTitle: 'Instance URL reachability test passed',
        passedSummary: 'Reached this instance at {url} ({latencyMs} ms).',
        failedTitle: 'Instance URL reachability test failed',
      },
    },
    confirm: {
      title: 'Administrator Account',
      subtitle: 'Reset initial credentials and apply configuration',
      lockedHint: 'Complete previous steps first',
      usernameLabel: 'New Administrator Username',
      usernamePlaceholder: 'Enter 3–32 characters username',
      usernameRequired: 'Please enter a new administrator username.',
      usernameInvalid: 'Username cannot contain control characters.',
      usernameLength: 'Username must be between {min} and {max} characters.',
      oldPasswordLabel: 'Current Password',
      oldPasswordPlaceholder: 'Enter current initial password',
      oldPasswordRequired: 'Please enter the current password.',
      newPasswordLabel: 'New Password',
      newPasswordPlaceholder: 'Enter 6–128 characters new password',
      newPasswordRequired: 'Please enter a new password.',
      passwordLength: 'Password must be between {min} and {max} characters.',
      passwordUnchanged: 'New password must differ from the current password.',
      confirmPasswordLabel: 'Confirm New Password',
      confirmPasswordPlaceholder: 'Re-enter new password',
      confirmPasswordRequired: 'Please confirm your new password.',
      passwordsDoNotMatch: 'The new password and confirmation do not match.',
      showPassword: 'Show password',
      hidePassword: 'Hide password',
      submit: 'Complete Setup',
      submitting: 'Applying configuration...',
      submitError: 'Failed to complete setup. Please try again.',
    },
    complete: {
      title: 'Setup Complete',
      subtitle: 'Sign in with your new administrator credentials.',
      restartRequired:
        'A restart of Flowloom Core is required for some changes to take effect.',
      goToLogin: 'Go to Sign In',
    },
  },
};
