trace window: 5376 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      44.8     0.55     1.36
AndroidOwner:measureAndLayout                           173      21.6     0.13     0.32
compose:lazy:prefetch:execute:urgent                     40      17.7     0.44     0.65
traversal                                                81      17.6     0.22     0.85
draw-VRI[MainActivity]                                   81      17.0     0.21     0.84
animation                                                73      15.3     0.21     0.38
Record View#draw()                                       81      12.5     0.15     0.78
input                                                    81      11.4     0.14     0.21
VRI[MainActivity]                                        81      11.3     0.14     0.21
AndroidOwner:draw                                        81      11.2     0.14     0.76
compose:lazy:prefetch:measure                            57      11.1     0.19     0.32
TextStringSimpleNode::measure                           112      10.2     0.09     0.21
compose:lazy:prefetch:compose                            57       9.5     0.17     0.27
Compose:recompose                                        95       7.7     0.08     0.22
AndroidOwner:onTouch                                     96       6.0     0.06     0.23
postAndWait                                              81       4.0     0.05     0.07
TextLayout:initLayout                                   112       3.8     0.03     0.08
compose:lazy:prefetch:apply                              57       3.6     0.06     0.10
PausedComposition:applyChanges                           57       3.4     0.06     0.10
Constructing StaticLayout                               112       3.2     0.03     0.07
AndroidOwner:outOfFrameExecutor                          55       3.0     0.05     0.10
Compose:deactivate                                       58       2.7     0.05     0.09
Compose:onForgotten                                      58       1.1     0.02     0.07
Choreographer#scheduleVsyncLocked                        82       1.0     0.01     0.02
Compose:recordChanges                                    57       0.6     0.01     0.02
deliverInputEvent src=0x# eventTimeNano=# id=0xc#         2       0.4     0.18     0.19
deliverInputEvent src=0x# eventTimeNano=# id=0xfa#d6      1       0.3     0.34     0.34
Choreographer#onVsync                                    81       0.3     0.00     0.01
ViewPostImeInputStage id=0xc#                             2       0.3     0.15     0.17
ViewPostImeInputStage id=0xfa#d68                         1       0.3     0.29     0.29
Compose:onPositionedCallbacks                            84       0.3     0.00     0.01
Compose:onRemembered                                     57       0.2     0.00     0.01
Recomposer:recompose                                      3       0.2     0.08     0.08
deliverInputEvent src=0x# eventTimeNano=# id=0xd#d        1       0.2     0.20     0.20
deliverInputEvent src=0x# eventTimeNano=# id=0xd#a#       1       0.2     0.20     0.20
deliverInputEvent src=0x# eventTimeNano=# id=0xc85ad      1       0.2     0.19     0.19
deliverInputEvent src=0x# eventTimeNano=# id=0xf33b#      1       0.2     0.18     0.18
ViewPostImeInputStage id=0xd#d                            1       0.2     0.17     0.17
ViewPostImeInputStage id=0xc85ad9be                       1       0.2     0.17     0.17
deliverInputEvent src=0x# eventTimeNano=# id=0xd4a3b      1       0.2     0.17     0.17

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     567.7     7.01     8.21
Drawing  0.00  0.00 #.00 #.00                            81     560.7     6.92     8.10
eglSwapBuffersWithDamageKHR                              81     523.6     6.46     7.61
egl::Surface::swapWithDamage                             81     523.2     6.46     7.60
WindowSurfaceVk::swapImpl                                81     522.9     6.46     7.60
WindowSurfaceVk::present                                 81     522.7     6.45     7.60
QueuePresentKHR                                          81     517.9     6.39     7.55
flush commands                                           81      21.0     0.26     0.38
~GraphicBuffer                                           81      15.4     0.19     0.36
freeBuffer                                               81      15.3     0.19     0.36
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.6     0.07     0.16
queueBuffer                                             162       9.0     0.06     0.15
ContextVk::flushAndSubmitCommands                       162       5.1     0.03     0.10
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       4.4     0.03     0.09
FillRectOp                                              710       3.5     0.00     0.05
Renderer::flushRenderPassCommands                       162       3.5     0.02     0.07
onFrameAvailable - VRI[MainActivity]#0(f:0,a:1)          81       3.4     0.04     0.08
RenderPassCommandBufferHelper::flushToPrimary           162       3.3     0.02     0.07
AtlasTextOp                                             554       3.1     0.01     0.05
SecondaryCommandBuffer::executeCommands                 244       2.8     0.01     0.06
PathStencilCoverOp                                      162       2.6     0.02     0.05
syncFrameState                                           81       2.5     0.03     0.05
prepareTree                                              81       2.2     0.03     0.04
acquireNextBufferLocked - VRI[MainActivity]#0(f:0,a:     51       1.8     0.03     0.05
CircularRRectOp                                         652       1.6     0.00     0.02
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.02
Renderer::flushOutsideRPCommands                         82       1.4     0.02     0.04
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.01     0.02
importBuffer                                             81       1.2     0.01     0.03
Acquire Swap Image Before Swap                           81       1.1     0.01     0.10
DrawAtlasPathOp                                         526       1.1     0.00     0.01
query                                                  1863       1.1     0.00     0.01
AcquireNextImageKHR                                      81       1.0     0.01     0.09
CommandQueue::submitCommands                            162       0.8     0.01     0.02
dequeueBuffer - VRI[MainActivity]#0(BLAST Consumer)0     81       0.8     0.01     0.09
reportMetricsWithPresentTime                             81       0.7     0.01     0.02
CircleOp                                                198       0.7     0.00     0.02
egl::Surface::prepareSwap                               162       0.6     0.00     0.01
CALLBACK_ANIMATION                                       79       0.6     0.01     0.01
FillRRectOp                                             162       0.6     0.00     0.02
