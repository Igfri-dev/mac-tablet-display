#import <Foundation/Foundation.h>
#import <CoreGraphics/CoreGraphics.h>
#import <unistd.h>

// CoreGraphics does not expose these virtual display classes in the public SDK.
@interface CGVirtualDisplayDescriptor : NSObject
@property (copy) NSString *name;
@property dispatch_queue_t queue;
@property unsigned int maxPixelsWide;
@property unsigned int maxPixelsHigh;
@property unsigned int vendorID;
@property unsigned int productID;
@property unsigned int serialNum;
@property CGSize sizeInMillimeters;
@property CGPoint redPrimary;
@property CGPoint greenPrimary;
@property CGPoint bluePrimary;
@property CGPoint whitePoint;
@end

@interface CGVirtualDisplayMode : NSObject
- (instancetype)initWithWidth:(unsigned int)width height:(unsigned int)height refreshRate:(double)rate;
@end

@interface CGVirtualDisplaySettings : NSObject
@property (copy) NSArray<CGVirtualDisplayMode *> *modes;
@property unsigned int hiDPI;
@end

@interface CGVirtualDisplay : NSObject
- (instancetype)initWithDescriptor:(CGVirtualDisplayDescriptor *)descriptor;
- (BOOL)applySettings:(CGVirtualDisplaySettings *)settings;
@property (readonly) CGDirectDisplayID displayID;
@end

static BOOL Supports(Class type, const SEL methods[], size_t count) {
    for (size_t index = 0; index < count; index++) {
        if (![type instancesRespondToSelector:methods[index]]) {
            return NO;
        }
    }
    return YES;
}

int main(void) {
    @autoreleasepool {
        Class descriptorClass = NSClassFromString(@"CGVirtualDisplayDescriptor");
        Class displayClass = NSClassFromString(@"CGVirtualDisplay");
        Class modeClass = NSClassFromString(@"CGVirtualDisplayMode");
        Class settingsClass = NSClassFromString(@"CGVirtualDisplaySettings");
        const SEL descriptorMethods[] = {
            @selector(setName:), @selector(setQueue:), @selector(setMaxPixelsWide:),
            @selector(setMaxPixelsHigh:), @selector(setVendorID:), @selector(setProductID:),
            @selector(setSerialNum:), @selector(setSizeInMillimeters:), @selector(setWhitePoint:),
            @selector(setRedPrimary:), @selector(setGreenPrimary:), @selector(setBluePrimary:)
        };
        if (!Supports(descriptorClass, descriptorMethods, sizeof(descriptorMethods) / sizeof(SEL)) ||
            ![displayClass instancesRespondToSelector:@selector(initWithDescriptor:)] ||
            ![displayClass instancesRespondToSelector:@selector(applySettings:)] ||
            ![displayClass instancesRespondToSelector:@selector(displayID)] ||
            ![modeClass instancesRespondToSelector:@selector(initWithWidth:height:refreshRate:)] ||
            ![settingsClass instancesRespondToSelector:@selector(setModes:)] ||
            ![settingsClass instancesRespondToSelector:@selector(setHiDPI:)]) {
            return 1;
        }

        CGVirtualDisplayDescriptor *descriptor = [descriptorClass new];
        descriptor.name = @"Mac Tablet Display Audio";
        descriptor.queue = dispatch_get_main_queue();
        descriptor.vendorID = 0x4d54;
        descriptor.productID = 0x4452;
        descriptor.serialNum = 1;
        descriptor.maxPixelsWide = 1920;
        descriptor.maxPixelsHigh = 1200;
        descriptor.sizeInMillimeters = CGSizeMake(315, 197);
        descriptor.whitePoint = CGPointMake(.3127, .3290);
        descriptor.redPrimary = CGPointMake(.6400, .3300);
        descriptor.greenPrimary = CGPointMake(.3000, .6000);
        descriptor.bluePrimary = CGPointMake(.1500, .0600);

        __attribute__((objc_precise_lifetime)) CGVirtualDisplay *display =
            [[displayClass alloc] initWithDescriptor:descriptor];
        CGVirtualDisplayMode *mode = [[modeClass alloc] initWithWidth:1920 height:1200 refreshRate:120];
        if (!display || !mode) {
            return 2;
        }
        CGVirtualDisplaySettings *settings = [settingsClass new];
        settings.hiDPI = 0;
        settings.modes = @[mode];
        if (![display applySettings:settings] || display.displayID == kCGNullDirectDisplay) {
            return 3;
        }
        printf("%u\n", display.displayID);
        fflush(stdout);

        // The owning app keeps stdin open. EOF also removes the display if the app crashes.
        dispatch_source_t lifetime = dispatch_source_create(DISPATCH_SOURCE_TYPE_READ, STDIN_FILENO, 0,
                                                            dispatch_get_main_queue());
        dispatch_source_set_event_handler(lifetime, ^{
            char ignored;
            if (read(STDIN_FILENO, &ignored, 1) <= 0) {
                exit(0);
            }
        });
        dispatch_resume(lifetime);
        [[NSRunLoop mainRunLoop] run];
    }
}
