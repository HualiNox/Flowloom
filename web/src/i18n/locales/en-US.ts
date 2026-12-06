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
    switchToDark: 'Switch to dark theme',
    switchToLight: 'Switch to light theme',
    switchLanguage: '切换至简体中文',
  },
  login: {
    title: 'Sign in',
    subtitle: 'Sign in to your Flowloom console',
    accountResetSuccess:
      'Administrator credentials were updated and all active sessions were signed out. Sign in with your new credentials.',
    usernameLabel: 'Administrator Username',
    usernamePlaceholder: 'Enter administrator username',
    passwordLabel: 'Password',
    passwordPlaceholder: 'Enter administrator password',
    showPassword: 'Show password',
    hidePassword: 'Hide password',
    submit: 'Sign in',
    submitting: 'Signing in...',
    usernameRequired: 'Please enter the administrator username.',
    passwordRequired: 'Please enter your password.',
    invalidCredentials: 'Invalid username or password.',
    networkError:
      'Unable to connect to the server. Verify that the service is running.',
    unknownError: 'Sign-in failed. Please try again.',
  },
  setupHint: {
    trigger: 'Initial setup guide',
    summary:
      'On first launch, Flowloom creates the administrator account and saves an initial password to disk:',
    usernameLabel: 'Default username:',
    passwordPathLabel: 'Password file:',
    passwordPathValue: 'secrets/initialAdminPassword',
    note: 'Once initial setup is complete, this file is removed automatically.',
  },
  session: {
    adminRole: 'Administrator',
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
    soonTag: 'Planned',
    nav: {
      overview: 'Overview',
      devices: 'Devices',
      workflows: 'Workflows',
      skills: 'Skills',
      settings: 'Settings',
    },
    overview: {
      title: 'Dashboard Overview',
      refreshError:
        'Failed to refresh status. Check that the service is running.',
    },
    empty: {
      title: 'Console Overview',
      description:
        'Connected device status, workflows, and skill updates will appear here.',
      modules: {
        devices: 'Device Management',
        workflows: 'Automation Workflows',
        skills: 'Skills',
      },
    },
    instanceCard: {
      title: 'Instance Information',
    },
  },
  devices: {
    title: 'Devices',
    refreshAction: 'Refresh',
    addAction: 'Add Device',
    creating: 'Generating...',
    networkError:
      'Unable to connect to the server. Verify that the service is running.',
    createError:
      'Failed to generate pairing command. Check the instance URL setting and try again.',
    statusError: 'Failed to check pairing status. Please try again.',
    errors: {
      INVALID_REGISTRATION_TOKEN:
        'Pairing code is invalid or expired. Please generate a new one.',
      INSTANCE_NOT_INITIALIZED:
        'Setup is not complete yet. Please finish initial setup first.',
      INVALID_AGENT_ID: 'Invalid device ID format.',
      AGENT_NOT_FOUND: 'Device not found or already removed.',
    },
    list: {
      title: 'Connected Devices',
      countLabel: '{count} total',
      loading: 'Loading devices...',
      loadError: 'Failed to load devices. Please try again.',
      deleteError: 'Failed to remove device. Please try again.',
      retry: 'Retry',
      unnamedDevice: 'Unnamed Device',
      online: 'Online',
      offline: 'Offline',
      viewDetail: 'Details',
      deleteAction: 'Remove',
      confirmDelete: 'Confirm',
      cancelDelete: 'Cancel',
    },
    empty: {
      title: 'No devices yet',
      description:
        'Click below to generate a pairing command and run it in the terminal on your target device.',
      cta: 'Add Device',
    },
    registration: {
      title: 'Add New Device',
      subtitle:
        'Run the command below in your target device terminal within 15 minutes. This page opens the device details automatically once paired.',
      pollingHint: 'Waiting for device · checking every 3s',
      refreshStatus: 'Check Now',
      regenerate: 'Regenerate',
      dismiss: 'Close',
      commandLabel: 'Terminal Pairing Command',
      copyCommand: 'Copy Command',
      copied: 'Copied',
      urlLabel: 'Instance URL',
      copyUrl: 'Copy URL',
      tokenLabel: 'Pairing Code',
      copyToken: 'Copy Code',
      status: {
        PENDING: 'Waiting',
        USED: 'Paired',
        EXPIRED: 'Expired',
      },
      usedTitle: 'Device paired',
      usedDescription: 'Your device is connected. Opening device details now.',
      expiredTitle: 'Pairing code expired',
      expiredDescription:
        'This pairing code has expired. Generate a new one to try again.',
      protocolTitle: 'How to Connect',
      protocolSteps: {
        create: 'Copy the pairing command above.',
        handshake: 'Paste and run it in the terminal on your target device.',
        confirm:
          'Wait a moment — once paired, this page opens the device details automatically.',
      },
    },
  },
  deviceDetail: {
    title: 'Device Details',
    backToDevices: 'Back to Devices',
    refresh: 'Refresh',
    loading: 'Loading device details...',
    loadError: 'Failed to load device details. Please try again.',
    notFoundTitle: 'Device not found',
    notFoundDescription:
      'This device could not be found. It may have been removed or the link is invalid.',
    deleteError: 'Failed to remove device. Please try again.',
    onlineBadge: 'Online',
    offlineBadge: 'Offline',
    identityCardTitle: 'Basic Information',
    hostnameLabel: 'Hostname',
    unnamedDevice: 'Unnamed Device',
    tagsLabel: 'Tags',
    noTags: 'None',
    platformLabel: 'Platform',
    versionLabel: 'Agent Version',
    agentIdLabel: 'Device ID',
    fingerprintLabel: 'Device Fingerprint',
    lastActiveLabel: 'Last Active',
    noActivity: 'No activity yet',
    fewSecondsAgo: 'A few seconds ago',
    fewMinutesAgo: 'A few minutes ago',
    createdAtLabel: 'Added',
    updatedAtLabel: 'Last Updated',
    unknownTime: 'Unknown',
    unknownValue: 'Unknown',
    clickToCopy: 'Click to copy',
    copied: 'Copied',
    deleteAction: 'Remove Device',
    confirmDelete: 'Confirm Removal',
    cancelDelete: 'Cancel',
    snapshot: {
      title: 'System Status',
      empty: 'No system status reported yet. Waiting for device telemetry.',
      cpuLabel: 'CPU Usage',
      memoryLabel: 'Memory',
      diskLabel: 'Storage',
      usedOfTotal: '{used} / {total}',
      processesLabel: 'Processes',
      processCountValue: '{count}',
      networkRxLabel: 'Inbound Rate',
      networkTxLabel: 'Outbound Rate',
      networkTotal: 'Total {total}',
    },
    terminal: {
      title: 'Remote Terminal',
      offlineNotice:
        'This device is currently offline. Connect once the device comes back online.',
      wsRequiredNotice:
        'This device is currently using HTTP fallback heartbeats without an active WebSocket primary channel.',
      disconnectedNotice: 'Terminal disconnected',
      idleTitle: 'Open Remote Login Terminal',
      idleDescription:
        'Connect to open a native system login prompt over the encrypted agent WebSocket tunnel.',
      connectAction: 'Connect Terminal',
      reconnectAction: 'Reconnect',
      disconnectAction: 'Disconnect',
      clearAction: 'Clear',
      fullscreen: 'Fullscreen',
      exitFullscreen: 'Exit Fullscreen',
      exitedWithCode: 'Session exited with code {code}',
      sessionEnded: 'Terminal session ended',
      status: {
        idle: 'Disconnected',
        connecting: 'Connecting...',
        connected: 'Connected',
        closed: 'Closed',
        error: 'Error',
      },
      errors: {
        AGENT_OFFLINE:
          'Device does not have an active WebSocket connection or is offline.',
        TERMINAL_SESSION_LIMIT:
          'Maximum number of concurrent terminal sessions reached for this device.',
        TERMINAL_OPEN_TIMEOUT:
          'Timed out waiting for the device to open a login terminal.',
        TERMINAL_UNAVAILABLE:
          'The target device could not launch a native OS login terminal.',
        UNAUTHORIZED:
          'Administrator session expired. Refresh the page and sign in again.',
        WS_FAILED:
          'Terminal WebSocket connection failed or closed unexpectedly.',
        UNKNOWN: 'Unable to start remote terminal session. Please try again.',
      },
    },
    empty: {
      title: 'More Features Coming Soon',
      description: 'Automation tasks and scheduled workflows will appear here.',
      modules: {
        tasks: 'Automation Tasks',
      },
    },
  },
  settings: {
    title: 'Settings',
    refreshAction: 'Refresh',
    networkError:
      'Unable to connect to the server. Verify that the service is running.',
    avatar: {
      title: 'Administrator Avatar',
      subtitle:
        'Customize the avatar shown in the sidebar account card and settings.',
      uploadAction: 'Upload Avatar',
      changeAction: 'Change Avatar',
      uploading: 'Uploading...',
      removeAction: 'Remove Avatar',
      removing: 'Removing...',
      hint: 'Supports PNG, JPG, WebP, or GIF. Images are center-cropped to a square and compressed under 2 MB before upload.',
      invalidType: 'Please select a valid PNG, JPG, WebP, or GIF image.',
      fileTooLarge: 'Image file is too large. Choose an image under 15 MB.',
      uploadError: 'Failed to upload avatar. Please try again.',
      deleteError: 'Failed to remove avatar. Please try again.',
    },
    account: {
      title: 'Administrator Account',
      subtitle: 'Update the administrator username or login password.',
      loadError: 'Failed to load administrator account details. Please retry.',
      sessionNotice:
        'For security, resetting credentials signs out all active sessions immediately and requires signing in again.',
      usernameLabel: 'Administrator Username',
      usernamePlaceholder: 'Enter a 3–32 character username',
      usernameRequired: 'Please enter an administrator username.',
      usernameInvalid: 'Username cannot contain control characters.',
      usernameLength: 'Username must be between {min} and {max} characters.',
      oldPasswordLabel: 'Current Password',
      oldPasswordPlaceholder: 'Enter current administrator password',
      oldPasswordRequired: 'Please enter the current password.',
      newPasswordLabel: 'New Password',
      newPasswordPlaceholder: 'Enter a 6–128 character password',
      newPasswordRequired: 'Please enter a new password.',
      passwordLength: 'Password must be between {min} and {max} characters.',
      passwordUnchanged: 'New password must differ from the current password.',
      confirmPasswordLabel: 'Confirm New Password',
      confirmPasswordPlaceholder: 'Re-enter new password',
      confirmPasswordRequired: 'Please confirm your new password.',
      passwordsDoNotMatch: 'The new password and confirmation do not match.',
      showPassword: 'Show password',
      hidePassword: 'Hide password',
      submit: 'Reset Account',
      submitting: 'Resetting...',
      submitError:
        'Failed to reset administrator account. Check your input and try again.',
      errors: {
        INVALID_USERNAME_LENGTH:
          'Username must be between 3 and 32 characters long.',
        INVALID_USERNAME_CHARACTERS:
          'Username cannot contain control characters or start or end with whitespace.',
        INVALID_PASSWORD_LENGTH:
          'Password must be between 6 and 128 characters long.',
        PASSWORDS_DO_NOT_MATCH:
          'The new password and confirmation do not match.',
        INVALID_OLD_PASSWORD: 'The current password is incorrect.',
        PASSWORD_UNCHANGED:
          'The new password must differ from the current password.',
        INVALID_AVATAR_FILE:
          'Invalid avatar image file. Upload a PNG, JPG, WebP, or GIF image.',
        AVATAR_TOO_LARGE: 'Avatar image size cannot exceed 2 MB.',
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
      subtitle: 'Choose a database type and complete the setup',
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
        'Host must not contain whitespace or special delimiters (/ ? & # \\ @).',
      portLabel: 'Port',
      portInvalid: 'Port must be an integer between 1 and 65535.',
      databaseLabel: 'Database Name',
      databasePlaceholder: 'e.g. flowloom',
      databaseRequired: 'Please enter the database name.',
      databaseInvalid:
        'Database name must be 1–63 characters of letters, digits, _, ., or -.',
      sqliteFixedPathLabel: 'Database File Location',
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
        DISABLE: 'DISABLE (Plaintext)',
        PREFER: 'PREFER (Try SSL first)',
        REQUIRE: 'REQUIRE (Force SSL)',
        VERIFY_CA: 'VERIFY_CA (Verify CA)',
        VERIFY_FULL: 'VERIFY_FULL (Verify CA & host)',
      },
      testAction: 'Test Connection',
      testing: 'Testing...',
      checkAction: 'Check Status',
      checking: 'Checking...',
      submit: 'Save Configuration',
      updateSubmit: 'Update Configuration',
      saving: 'Saving...',
      test: {
        passedTitle: 'Database pre-check passed',
        passedSummary:
          'Engine {version} ({pendingMigrations} pending migrations), ready for this instance.',
        failedTitle: 'Database pre-check failed',
        sqlitePassedTitle: 'Database status check passed',
        sqlitePassedExistingSummary:
          'Database file is writable and ready for this instance.',
        sqlitePassedMissingSummary:
          'Storage path is writable. The database file will be created automatically once setup is complete.',
        sqliteFailedTitle: 'Database status check failed',
        sqlitePermissionDeniedSummary:
          'Write access is unavailable. Check permissions for the file or folder and try again.',
        sqliteHasExistingDataSummary:
          'This database file already contains data. Back up and clear it before continuing to avoid conflicts.',
        stages: {
          CONNECTIVITY: 'Connectivity',
          PERMISSIONS: 'Permissions',
          MIGRATION: 'Schema & Migration',
        },
        status: {
          PASSED: 'Passed',
          FAILED: 'Failed',
          SKIPPED: 'Skipped',
        },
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
      usernamePlaceholder: 'Enter a 3–32 character username',
      usernameRequired: 'Please enter a new administrator username.',
      usernameInvalid: 'Username cannot contain control characters.',
      usernameLength: 'Username must be between {min} and {max} characters.',
      oldPasswordLabel: 'Current Password',
      oldPasswordPlaceholder: 'Enter current initial password',
      oldPasswordRequired: 'Please enter the current password.',
      newPasswordLabel: 'New Password',
      newPasswordPlaceholder: 'Enter a 6–128 character password',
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
        'A restart of Flowloom is required for some changes to take effect.',
      goToLogin: 'Go to Sign In',
    },
  },
};
