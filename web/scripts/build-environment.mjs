export function configureBuildEnvironment() {
  // --mode development selects localhost origins, not development compilation.
  process.env.NODE_ENV = 'production';
}
