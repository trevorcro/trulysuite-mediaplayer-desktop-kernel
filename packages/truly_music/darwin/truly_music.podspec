# truly_music on the iPhone and the Mac through CocoaPods, for a build with
# Swift Package Manager off (Package.swift is the same code).
Pod::Spec.new do |s|
  s.name             = 'truly_music'
  s.version          = '0.1.0'
  s.summary          = 'Truly music: the song on the lock screen and in the car, and their buttons.'
  s.homepage         = 'https://trulysuite.com'
  s.license          = { :type => 'Proprietary' }
  s.author           = { 'Truly Suite' => 'trulysuite.com' }
  s.source           = { :path => '.' }
  s.source_files     = 'truly_music/Sources/truly_music/**/*.swift'
  s.resource_bundles = { 'truly_music_privacy' => ['truly_music/Sources/truly_music/PrivacyInfo.xcprivacy'] }
  s.ios.dependency 'Flutter'
  s.osx.dependency 'FlutterMacOS'
  s.ios.deployment_target = '15.0'
  s.osx.deployment_target = '12.0'
  s.swift_version    = '5.0'
end
