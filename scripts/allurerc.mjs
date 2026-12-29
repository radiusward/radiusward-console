// Copyright 2026 The radiusward Authors
// SPDX-License-Identifier: Apache-2.0
//
// Allure 3 configuration of the published test report; scripts/test-report.sh sets the values. A plain object: it must
// load without the allure package installed.
const env = process.env;

export default {
  name: "radiusward-console · Tests",
  output: env.REPORT_OUTPUT,
  historyPath: env.REPORT_HISTORY,
  historyLimit: 30,
  variables: {
    Commit: env.REPORT_COMMIT ?? "local",
    Workflow: env.REPORT_RUN_URL ?? "local",
    Java: "25",
  },
  plugins: {
    awesome: {
      options: {
        reportName: "radiusward-console · Tests",
        singleFile: false,
        reportLanguage: "en",
      },
    },
  },
};
