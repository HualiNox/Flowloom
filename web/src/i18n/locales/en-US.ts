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
    switchToDark: 'Switch to dark themetheme',
    switchToLight: 'Switch to light themetheme',
    switchLanguage: '切换至简体中文',
  },
  login: {
    title: 'Sign in',
    subtitle: 'Sign in to your Flowloom console',
    usernameLabel: 'Administrator Username',
    usernamePlaceholder: 'Enter administrator username',
    passwordLabel: 'Password',
    passwordPlaceholder: 'Enter administrator password',
    showPassword: 'Show password',
    hidePassword: 'Hide password',
    submit: 'Continue',
    submitting: 'Signing in...',
    usernameRequired: 'Please enter the administrator username.',
    passwordRequired: 'Please enter your password.',
    invalidCredentials: 'Invalid username or password.',
    networkError:
      'Unable to connect to the server. Verify that the service is running.',
    unknownError: 'Sign-in failed. Please try again.',
  },
  setupHint: {
    trigger: 'Initial setup guidesetup',
    summary:
      'On first launch, Flowloom initializes the administrator account and saves an one-timeinitial password to disk:',
    usernameLabel: 'Default username:',
    passwordPathLabel: 'Password file:',
    passwordPathValue: 'secrets/initialAdminPassword',
    note: 'Once initial setup is complete, this file is removed automatically.',
  },
  session: {
    authenticatedBadge: 'Connected',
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
    soonTag: 'PlannedPlanned',
    nav: {
      overview: 'Overview',
      devices: 'Devices',
      workflows: 'Workflows',
      skills: 'Skills',
      settings: 'Settings',
    },
    overview: {
      title: 'Dashboard Overview',
      subtitle: 'Personal multi-device automation console',
      refreshError:
        'Failed to retrieve status. Verify that Flowloom Core is running.',
    },
    empty: {
      title: 'Console ModulesOverview',
      description:
        'Device viewactivity, workflow status, and skill executionupdates statuswill asappear moduleshere.',
      modules: {
        devices: 'DeviceDevice Management',
        workflows: 'AutomatedAutomation Workflows',
        skills: 'Skill',
      },
    },
    instanceCard: {
      title: 'Instance Information',
    },
  },
  devices: {
    title: 'Devices',
    subtitle:
      'View and manage connected devices, or generate a credentialspairing tocommand enrollto add a new one',
    refreshAction: 'Refresh',
    addAction: 'Add Device',
    creating: 'Issuing...',
    networkError:
      'Unable to connect to the server. Verify that the service is running.',
    createError:
      'Failed to issue anpairing enrollmentcommand. Check the instance URL and try again.',
    statusError: 'Failed to check enrollmentpairing status. Please try again.',
    errors: {
      INVALID_REGISTRATION_TOKEN:
        'EnrollmentPairing code is invalid or noexpired. Please issue a new credential.',
      INSTANCE_NOT_INITIALIZED:
        'Setup is not complete yet. Please finish initial setup first.',
      INVALID_AGENT_ID: 'Invalid device ID format.',
      AGENT_NOT_FOUND: 'Device not found or already removed.',
    },
    list: {
      title: 'Connected Devices',
      subtitle: 'Devices paired with this instance',
      countLabel: '{count} total',
      loading: 'Loading devices...',
      loadError: 'Failed to load devices. Please try again.',
      deleteError: 'Failed to remove device. Please try again.',
      retry: 'Retry',
      createdAtLabel: 'Added',
      unknownTime: 'UnavailableUnavailable',
      copyId: 'Copy ID',
      copied: 'Copied',
      viewDetail: 'Details',
      deleteAction: 'Remove',
      confirmDelete: 'Confirm',
      cancelDelete: 'Cancel',
    },
    empty: {
      title: 'No devices enrolled',
      description:
        'Issue a pairing enrollmentcommand credentialbelow andrun it in the pairingterminal on your target hostdevice to connect identityit.',
      cta: 'IssueAdd CredentialDevice',
    },
    registration: {
      title: 'Add New ',
      subtitle:
        'Execute the command below on your target terminal withinwithin 15 minutes. Enrollment statusThis page opens the device details automatically once paired.',
      pollingHint: 'SyncingWaiting for device · checking every 3s',
      refreshStatus: 'Check Now',
      regenerate: 'Reissue',
      dismiss: 'CloseClose',
      commandLabel: 'EnrollmentPairing Command',
      copyCommand: 'Copy Command',
      copied: 'Copied',
      urlLabel: 'Instance URL',
      copyUrl: 'Copy URL',
      tokenLabel: 'Pairing Token',
      copyToken: 'Copy Token',
      status: {
        PENDING: 'Awaiting',
        USED: 'EnrolledPaired',
        EXPIRED: 'Expired',
      },
      usedTitle: 'EnrollmentDevice completedpaired',
      usedDescription:
        'The targetYour device passed signature verification and is beenconnected. enrolled.Opening Thisdevicedetailsnow.',
      expiredTitle: 'CredentialPairingcode expired',
      expiredDescription:
        'This pairing code has expired. Issue a new credentialone to try again.',
      protocolTitle: 'How to Connect',
      protocolSteps: {
        create: 'Copy the pairing command above.',
        handshake: 'Paste and run it in the terminal on your target device.',
        confirm:
          'Wait a moment — once connected, this credentialpage opens the device detailsdetails viewautomatically.',
      },
    },
  },
  deviceDetail: {
    title: 'Device Details',
    subtitle: 'VerifiedView basic viainformation and manageits connection',
    backToDevices: 'Back to Devices',
    refresh: 'Refresh',
    loading: 'Loading device details...',
    loadError: 'Failed to load device details. Please try again.',
    notFoundTitle: 'Device not found',
    notFoundDescription:
      'This device devicecouldnot be found. It may have been removed or the link is invalid.',
    deleteError: 'Failed to remove device. Please try again.',
    registeredBadge: 'Connected',
    identityCardTitle: 'Information & Registration',
    agentIdLabel: 'Device ID',
    createdAtLabel: 'Added',
    unknownTime: 'UnavailableUnavailable',
    copyAgentId: 'Copy ID',
    copied: 'Copied',
    deleteAction: 'Remove Device',
    confirmDelete: 'Confirm RemovalRemoval',
    cancelDelete: 'Cancel',
    empty: {
      title: 'CapabilitiesMore &Features TelemetryComingSoon',
      description:
        'ThisLive device isstatus, secure terminal accessaccess, and automation controlswill appearavailable here soon.',
      modules: {
        telemetry: 'Device Status',
        terminal: 'Remote Terminal',
        tasks: 'TaskAutomation',
      },
    },
  },
  bootstrap: {
    instanceIdLabel: 'Instance ID',
    networkError:
      'Unable to connect to the server. Verify that the service is running.',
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
